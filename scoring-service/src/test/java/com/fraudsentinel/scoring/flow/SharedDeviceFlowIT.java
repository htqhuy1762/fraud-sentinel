package com.fraudsentinel.scoring.flow;

import com.fraudsentinel.scoring.TestcontainersConfig;
import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.ScoreResult;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import com.fraudsentinel.scoring.feature.DeviceAccounts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/** Rule DEV_SHARED (từ 5 tài khoản chung một thiết bị trong 30 ngày) đi hết vòng Kafka → Redis → chấm inline. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class SharedDeviceFlowIT {

    /** 03:00Z = 10:00 giờ VN → TIME_NIGHT không hit. */
    private static final Instant T = Instant.parse("2026-10-15T03:00:00Z");
    /** Dưới ngưỡng 10 triệu của DEV_NEW_AMT: rule chỉ xét thiết bị, không xét số tiền. */
    private static final long AMOUNT = 100_000;

    @Value("${local.server.port}") int port;
    @Value("${app.topics.transactions}") String topic;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired JsonMapper json;
    @Autowired DeviceAccounts deviceAccounts;

    private final HttpClient http = HttpClient.newHttpClient();

    // 1. Đã có 4 tài khoản (2 bị từ chối vẫn tính) → tài khoản thứ 5 bị REVIEW ngay giao dịch đầu tiên
    @Test
    void fifth_account_on_a_device_is_flagged_and_declined_attempts_count() throws Exception {
        String device = rnd("DEV");
        String first = rnd("ACC");
        publishCompleted(first, device, TxnStatus.EXECUTED);
        publishCompleted(rnd("ACC"), device, TxnStatus.EXECUTED);
        publishCompleted(rnd("ACC"), device, TxnStatus.DECLINED);
        publishCompleted(rnd("ACC"), device, TxnStatus.DECLINED);
        // Khác tài khoản = khác partition, không có thứ tự → chờ đủ số, không dùng sự kiện mốc
        await().atMost(Duration.ofSeconds(30))
                .untilAsserted(() -> assertThat(deviceAccounts.countIncluding(device, first, T)).isEqualTo(4));

        assertThat(score(first, device, T).decision()).isEqualTo(Decision.APPROVE);

        ScoreResult fifth = score(rnd("ACC"), device, T);
        assertThat(fifth.decision()).isEqualTo(Decision.REVIEW);
        assertThat(fifth.reasons()).containsExactly("DEV_SHARED");
    }

    // 2. Cửa sổ 30 ngày tính theo thời điểm giao dịch
    @Test
    void accounts_outside_the_window_are_not_counted() throws Exception {
        String device = rnd("DEV");
        recordAccounts(device, 4, T);

        assertThat(score(rnd("ACC"), device, T.plus(Duration.ofDays(30))).reasons()).containsExactly("DEV_SHARED");
        assertThat(score(rnd("ACC"), device, T.plus(Duration.ofDays(30)).plusMillis(1)).reasons()).isEmpty();
    }

    // 3. Một khách giao dịch nhiều lần trên máy của mình vẫn chỉ là một tài khoản
    @Test
    void repeated_use_by_the_same_account_counts_once() {
        String device = rnd("DEV");
        String account = rnd("ACC");
        for (int i = 0; i < 10; i++) {
            deviceAccounts.recordUse(device, account, T.plusSeconds(i));
        }

        assertThat(deviceAccounts.countIncluding(device, account, T)).isEqualTo(1);
    }

    // 4. Rule chỉ đọc: gọi chấm điểm mà chưa có giao dịch hoàn tất thì không làm tăng số đếm
    @Test
    void scoring_alone_does_not_register_accounts() throws Exception {
        String device = rnd("DEV");
        for (int i = 0; i < 6; i++) {
            assertThat(score(rnd("ACC"), device, T).decision()).isEqualTo(Decision.APPROVE);
        }
    }

    // 5. Replay sự kiện cũ không được kéo tài khoản ra khỏi cửa sổ
    @Test
    void replayed_older_event_does_not_move_last_use_back() {
        String device = rnd("DEV");
        String account = rnd("ACC");
        deviceAccounts.recordUse(device, account, T);
        deviceAccounts.recordUse(device, account, T.minus(Duration.ofDays(20)));

        // Ở T + 15 ngày: mốc T còn trong cửa sổ, mốc T - 20 ngày thì không
        assertThat(deviceAccounts.countIncluding(device, rnd("ACC"), T.plus(Duration.ofDays(15)))).isEqualTo(2);
    }

    private void recordAccounts(String device, int accounts, Instant at) {
        for (int i = 0; i < accounts; i++) {
            deviceAccounts.recordUse(device, rnd("ACC"), at);
        }
    }

    private void publishCompleted(String account, String device, TxnStatus status) throws Exception {
        Transaction txn = new Transaction(UUID.randomUUID().toString(), account, BigDecimal.valueOf(AMOUNT), "VND",
                "MOBILE", rnd("RCV"), device, "10.0.0.1", T);
        Decision inline = status == TxnStatus.EXECUTED ? Decision.APPROVE : Decision.BLOCK;
        TransactionCompletedEvent event = new TransactionCompletedEvent(txn, inline, status);
        kafka.send(topic, account, json.writeValueAsString(event)).get(5, TimeUnit.SECONDS);
    }

    private ScoreResult score(String account, String device, Instant at) throws Exception {
        String body = """
                {"txnId":"%s","accountId":"%s","amount":%d,"currency":"VND","channel":"MOBILE",
                 "receiverAccount":"%s","deviceId":"%s","timestamp":"%s"}
                """.formatted(UUID.randomUUID(), account, AMOUNT, rnd("RCV"), device, at);
        HttpResponse<String> response = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/score"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readValue(response.body(), ScoreResult.class);
    }

    private static String rnd(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
