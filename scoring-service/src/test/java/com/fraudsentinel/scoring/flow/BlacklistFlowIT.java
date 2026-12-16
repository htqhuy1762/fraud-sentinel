package com.fraudsentinel.scoring.flow;

import com.fraudsentinel.scoring.TestcontainersConfig;
import com.fraudsentinel.scoring.alert.Alert;
import com.fraudsentinel.scoring.alert.AlertRepository;
import com.fraudsentinel.scoring.blacklist.BlacklistEntryView;
import com.fraudsentinel.scoring.blacklist.BlacklistRepository;
import com.fraudsentinel.scoring.blacklist.BlacklistService;
import com.fraudsentinel.scoring.blacklist.BlacklistSource;
import com.fraudsentinel.scoring.blacklist.BlacklistType;
import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.ScoreResult;
import com.fraudsentinel.scoring.domain.Stage;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfig.class)
class BlacklistFlowIT {

    private static final String ANALYST = "analyst-it";

    @Value("${local.server.port}") int port;
    @Autowired JsonMapper json;
    @Autowired AlertRepository alerts;
    @Autowired BlacklistRepository blacklist;
    @Autowired BlacklistService blacklistService;
    @Autowired StringRedisTemplate redis;

    private final HttpClient http = HttpClient.newHttpClient();

    // 1. Analyst chặn tay tài khoản nhận → giao dịch tới tài khoản đó bị BLOCK
    @Test
    void manually_blacklisted_receiver_is_blocked_inline() throws Exception {
        String mule = rnd("MULE");
        addManual(BlacklistType.ACCOUNT, mule);

        ScoreResult result = score(rnd("ACC"), mule, rnd("DEV"), 1_000_000);

        assertThat(result.decision()).isEqualTo(Decision.BLOCK);
        assertThat(result.reasons()).containsExactly("BLACKLIST");
    }

    // 2. Vòng phản hồi: confirm fraud → tự chặn receiver + device, KHÔNG chặn sender (nạn nhân)
    @Test
    void confirmed_fraud_blacklists_receiver_and_device_but_not_sender() throws Exception {
        String victim = rnd("VICTIM");
        String mule = rnd("MULE");
        String device = rnd("DEV");

        // 60 triệu → AMT_HIGH (60) → REVIEW → có alert để analyst xử lý
        ScoreResult first = score(victim, mule, device, 60_000_000);
        assertThat(first.decision()).isEqualTo(Decision.REVIEW);

        Long alertId = awaitInlineAlert(first.txnId()).getId();
        post("/api/v1/alerts/" + alertId + "/assign", null);
        HttpResponse<String> resolved = post("/api/v1/alerts/" + alertId + "/resolve",
                "{\"outcome\":\"CONFIRMED_FRAUD\",\"note\":\"mule confirmed\"}");
        assertThat(resolved.statusCode()).isEqualTo(200);

        // Listener AFTER_COMMIT chạy đồng bộ trên thread của request → không cần await
        assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.ACCOUNT, mule))
                .hasValueSatisfying(e -> {
                    assertThat(e.getSource()).isEqualTo(BlacklistSource.CONFIRMED_CASE);
                    assertThat(e.getSourceRef()).isEqualTo(String.valueOf(alertId));
                    assertThat(e.getCreatedBy()).isEqualTo(ANALYST);
                    assertThat(e.getExpiresAt()).isNull();   // chặn vĩnh viễn
                });
        assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.DEVICE, device)).isPresent();
        assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.ACCOUNT, victim)).isEmpty();

        // Nạn nhân khác chuyển tiền tới cùng mule → bị chặn ngay ở inline
        ScoreResult next = score(rnd("OTHER"), mule, rnd("DEV"), 1_000_000);
        assertThat(next.decision()).isEqualTo(Decision.BLOCK);
        // Nạn nhân vẫn chuyển tiền bình thường tới người khác
        assertThat(score(victim, rnd("FRIEND"), rnd("DEV"), 1_000_000).decision()).isEqualTo(Decision.APPROVE);
    }

    // 3. Mục đã gỡ thì không còn chặn; gỡ lần 2 → 409
    @Test
    void removed_entry_no_longer_blocks() throws Exception {
        String mule = rnd("MULE");
        BlacklistEntryView entry = addManual(BlacklistType.ACCOUNT, mule);
        assertThat(score(rnd("ACC"), mule, null, 1_000_000).decision()).isEqualTo(Decision.BLOCK);

        assertThat(delete("/api/v1/blacklist/" + entry.id()).statusCode()).isEqualTo(200);

        assertThat(score(rnd("ACC"), mule, null, 1_000_000).decision()).isEqualTo(Decision.APPROVE);
        assertThat(delete("/api/v1/blacklist/" + entry.id()).statusCode()).isEqualTo(409);
    }

    // 4. Reconcile dựng lại key bị mất và xóa key lạc
    @Test
    void reconcile_rebuilds_lost_keys_and_deletes_stray_ones() throws Exception {
        String mule = rnd("MULE");
        BlacklistEntryView entry = addManual(BlacklistType.ACCOUNT, mule);
        String lostKey = "bl:ACCOUNT:" + mule;
        String strayKey = "bl:DEVICE:" + rnd("GHOST");

        redis.delete(lostKey);                              // giả lập SET sau commit bị lỗi
        redis.opsForValue().set(strayKey, "999999999");     // giả lập DEL sau commit bị lỗi
        assertThat(score(rnd("ACC"), mule, null, 1_000_000).decision()).isEqualTo(Decision.APPROVE); // lọt!

        blacklistService.reconcile();

        assertThat(redis.opsForValue().get(lostKey)).isEqualTo(String.valueOf(entry.id()));
        assertThat(redis.hasKey(strayKey)).isFalse();
        assertThat(score(rnd("ACC"), mule, null, 1_000_000).decision()).isEqualTo(Decision.BLOCK);
    }

    // ---------- helpers ----------

    private static String rnd(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private ScoreResult score(String sender, String receiver, String device, long amount) throws Exception {
        // 03:00Z = 10:00 giờ VN → TIME_NIGHT không hit; txnId ngẫu nhiên → VEL_BURST không hit
        String body = """
                {"txnId":"%s","accountId":"%s","amount":%d,"currency":"VND","channel":"MOBILE",
                 "receiverAccount":%s,"deviceId":%s,"timestamp":"2026-12-16T03:00:00Z"}
                """.formatted(UUID.randomUUID(), sender, amount, quote(receiver), quote(device));
        HttpResponse<String> response = send(request("/api/v1/score")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)));
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readValue(response.body(), ScoreResult.class);
    }

    private BlacklistEntryView addManual(BlacklistType type, String value) throws Exception {
        HttpResponse<String> response = post("/api/v1/blacklist",
                "{\"type\":\"%s\",\"value\":\"%s\",\"reason\":\"it\"}".formatted(type, value));
        assertThat(response.statusCode()).isEqualTo(201);
        return json.readValue(response.body(), BlacklistEntryView.class);
    }

    private Alert awaitInlineAlert(String txnId) {
        // alert đi qua Kafka rule-alerts → AlertConsumer → DB: bất đồng bộ nên phải chờ
        return await().atMost(Duration.ofSeconds(30)).until(
                () -> alerts.findByTxnIdAndStage(txnId, Stage.INLINE), Optional::isPresent).get();
    }

    private HttpResponse<String> post(String path, String jsonBody) throws Exception {
        HttpRequest.Builder b = request(path).header("X-Analyst-Id", ANALYST);
        if (jsonBody == null) {
            b.POST(HttpRequest.BodyPublishers.noBody());
        } else {
            b.header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(jsonBody));
        }
        return send(b);
    }

    private HttpResponse<String> delete(String path) throws Exception {
        return send(request(path).header("X-Analyst-Id", ANALYST).DELETE());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    }

    private HttpResponse<String> send(HttpRequest.Builder builder) throws Exception {
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private static String quote(String s) {
        return s == null ? "null" : "\"" + s + "\"";
    }
}
