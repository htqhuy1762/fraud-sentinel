package com.fraudsentinel.scoring.flow;

import com.fraudsentinel.scoring.TestcontainersConfig;
import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.ScoreResult;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import com.fraudsentinel.scoring.feature.DeviceHistory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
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

/**
 * Rule DEV_NEW_AMT (thiết bị mới + số tiền lớn) đi hết vòng: core báo kết quả qua Kafka →
 * FeatureUpdater ghi thiết bị vào Redis → lần chấm inline sau đọc lại.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class DeviceHistoryFlowIT {

    /** 03:00Z = 10:00 giờ VN → TIME_NIGHT không hit. */
    private static final Instant T = Instant.parse("2026-10-15T03:00:00Z");
    /** Trên ngưỡng 10 triệu của DEV_NEW_AMT, dưới ngưỡng 50 triệu của AMT_HIGH. */
    private static final long AMOUNT = 20_000_000;

    @Value("${local.server.port}") int port;
    @Value("${app.topics.transactions}") String topic;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired JsonMapper json;
    @Autowired DeviceHistory devices;
    @Autowired StringRedisTemplate redis;

    private final HttpClient http = HttpClient.newHttpClient();

    // 1. Thiết bị chưa từng thấy + số tiền lớn → REVIEW; giao dịch EXECUTED làm thiết bị thành quen → APPROVE
    @Test
    void executed_transaction_makes_the_device_known_for_later_inline_scoring() throws Exception {
        String account = rnd("ACC");
        String device = rnd("DEV");

        ScoreResult first = score(account, device, T);
        assertThat(first.decision()).isEqualTo(Decision.REVIEW);
        assertThat(first.reasons()).containsExactly("DEV_NEW_AMT");

        publishCompleted(account, device, T, TxnStatus.EXECUTED);
        awaitKnown(account, device, T);

        ScoreResult second = score(account, device, T.plus(Duration.ofHours(1)));
        assertThat(second.decision()).isEqualTo(Decision.APPROVE);
        assertThat(second.reasons()).isEmpty();
    }

    // 2. Bị chặn rồi thử lại không được "rửa" thiết bị thành quen
    @Test
    void declined_transaction_does_not_make_the_device_known() throws Exception {
        String account = rnd("ACC");
        String declinedDevice = rnd("DEV");
        String marker = rnd("DEV");

        publishCompleted(account, declinedDevice, T, TxnStatus.DECLINED);
        // Cùng tài khoản = cùng partition, xử lý SAU sự kiện trên: thấy marker là chắc chắn sự kiện DECLINED đã xong
        publishCompleted(account, marker, T, TxnStatus.EXECUTED);
        awaitKnown(account, marker, T);

        assertThat(devices.isKnown(account, declinedDevice, T)).isFalse();
        ScoreResult retry = score(account, declinedDevice, T.plus(Duration.ofMinutes(5)));
        assertThat(retry.decision()).isEqualTo(Decision.REVIEW);
        assertThat(retry.reasons()).containsExactly("DEV_NEW_AMT");
    }

    // 3. Retention 90 ngày tính theo thời điểm giao dịch, không theo giờ máy
    @Test
    void device_unused_for_longer_than_retention_counts_as_new_again() throws Exception {
        String account = rnd("ACC");
        String device = rnd("DEV");

        publishCompleted(account, device, T, TxnStatus.EXECUTED);
        awaitKnown(account, device, T);

        assertThat(score(account, device, T.plus(Duration.ofDays(89))).decision()).isEqualTo(Decision.APPROVE);
        ScoreResult afterRetention = score(account, device, T.plus(Duration.ofDays(91)));
        assertThat(afterRetention.decision()).isEqualTo(Decision.REVIEW);
        assertThat(afterRetention.reasons()).containsExactly("DEV_NEW_AMT");
    }

    // 4. Sự kiện cũ đến sau (vd. replay từ dead letter) không được kéo lùi mốc "dùng lần cuối"
    @Test
    void replayed_older_event_does_not_move_last_seen_back() throws Exception {
        String account = rnd("ACC");
        String device = rnd("DEV");
        String marker = rnd("DEV");

        publishCompleted(account, device, T, TxnStatus.EXECUTED);
        publishCompleted(account, device, T.minus(Duration.ofDays(30)), TxnStatus.EXECUTED);
        publishCompleted(account, marker, T, TxnStatus.EXECUTED);
        awaitKnown(account, marker, T);

        assertThat(redis.opsForHash().get("dev:acc:" + account, device))
                .isEqualTo(String.valueOf(T.toEpochMilli()));
        // Nếu mốc bị kéo về T - 30 ngày thì ở T + 80 ngày thiết bị đã quá 90 ngày
        assertThat(devices.isKnown(account, device, T.plus(Duration.ofDays(80)))).isTrue();
    }

    private void awaitKnown(String account, String device, Instant at) {
        await().atMost(Duration.ofSeconds(30)).until(() -> devices.isKnown(account, device, at));
    }

    private void publishCompleted(String account, String device, Instant at, TxnStatus status) throws Exception {
        Transaction txn = new Transaction(UUID.randomUUID().toString(), account, BigDecimal.valueOf(AMOUNT), "VND",
                "MOBILE", rnd("RCV"), device, "10.0.0.1", at);
        Decision inline = status == TxnStatus.EXECUTED ? Decision.REVIEW : Decision.BLOCK;
        TransactionCompletedEvent event = new TransactionCompletedEvent(txn, inline, status);
        kafka.send(topic, account, json.writeValueAsString(event)).get(5, TimeUnit.SECONDS);
    }

    private ScoreResult score(String account, String device, Instant at) throws Exception {
        // txnId ngẫu nhiên, mỗi tài khoản chấm ≤ 2 lần → VEL_BURST không hit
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
