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
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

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
    @Autowired @Qualifier("redis") GenericContainer<?> redisContainer;
    @Autowired LettuceConnectionFactory redisConnectionFactory;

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

        // 20 triệu, thiết bị mới → chỉ DEV_NEW_AMT (50) → REVIEW → có alert để analyst xử lý
        ScoreResult first = score(victim, mule, device, 20_000_000);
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

    // 5. Hai case cùng mule được xác nhận cùng lúc: cả hai cùng qua bước kiểm tra rồi cùng INSERT mule.
    //    Bên thua không được rollback cả transaction và làm mất thiết bị của case đó.
    @Test
    void concurrent_confirmed_cases_for_the_same_mule_block_every_device() throws Exception {
        for (int round = 0; round < 20; round++) {
            String mule = rnd("MULE");
            String device1 = rnd("DEV");
            String device2 = rnd("DEV");

            concurrently(List.of(
                    () -> { blacklistService.addFromConfirmedCase(1L, mule, device1, ANALYST); return null; },
                    () -> { blacklistService.addFromConfirmedCase(2L, mule, device2, ANALYST); return null; }));

            assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.ACCOUNT, mule)).isPresent();
            assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.DEVICE, device1)).isPresent();
            assertThat(blacklist.findByTypeAndValueAndRemovedAtIsNull(BlacklistType.DEVICE, device2)).isPresent();
        }
    }

    // 6. Hai analyst chặn tay cùng một giá trị cùng lúc → một bên 201, bên kia 409 (không phải 500)
    @Test
    void concurrent_manual_adds_return_one_created_and_one_conflict() throws Exception {
        for (int round = 0; round < 10; round++) {
            String body = "{\"type\":\"ACCOUNT\",\"value\":\"%s\",\"reason\":\"it\"}".formatted(rnd("MULE"));

            List<Integer> statuses = concurrently(List.of(
                    () -> post("/api/v1/blacklist", body).statusCode(),
                    () -> post("/api/v1/blacklist", body).statusCode()));

            assertThat(statuses).containsExactlyInAnyOrder(201, 409);
        }
    }

    // 7. Lệnh DEL của lần gỡ chạy trễ, sau khi mục mới cho cùng giá trị đã SET key:
    //    key của mục mới phải còn nguyên, nếu không kẻ gian lọt tới lần reconcile sau
    @Test
    void late_delete_of_a_removed_entry_keeps_the_key_of_a_newer_entry() throws Exception {
        String mule = rnd("MULE");
        BlacklistEntryView entry = addManual(BlacklistType.ACCOUNT, mule);
        String key = "bl:ACCOUNT:" + mule;
        redis.opsForValue().set(key, "newer-entry-id");

        assertThat(delete("/api/v1/blacklist/" + entry.id()).statusCode()).isEqualTo(200);

        assertThat(redis.opsForValue().get(key)).isEqualTo("newer-entry-id");
        redis.delete(key);
    }

    // 8. Redis treo (docker pause: kết nối TCP còn đó nhưng không trả lời, giống timeout thật).
    //    Invariant 4: BLACKLIST và VEL_BURST bị bỏ qua, request vẫn 200 và phải xong trước khi core cắt ở 2 s.
    //    Container Redis dùng chung với các IT khác, nên luôn unpause trong finally.
    @Test
    void redis_outage_fails_open_within_the_core_timeout_and_blocking_resumes_after_recovery() throws Exception {
        String mule = rnd("MULE");
        addManual(BlacklistType.ACCOUNT, mule);

        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        try {
            long started = System.nanoTime();
            ScoreResult result = score(rnd("ACC"), mule, rnd("DEV"), 60_000_000);
            Duration took = Duration.ofNanos(System.nanoTime() - started);

            // Chỉ còn AMT_HIGH (60) → REVIEW; nếu Redis chạy thì mule này bị BLOCK
            assertThat(result.decision()).isEqualTo(Decision.REVIEW);
            assertThat(result.reasons()).containsExactly("AMT_HIGH");
            assertThat(took).isLessThan(Duration.ofSeconds(2));
        } finally {
            redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
        }

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(score(rnd("ACC"), mule, rnd("DEV"), 1_000_000).decision()).isEqualTo(Decision.BLOCK));
    }

    // 9. Case 8 chỉ phủ kết nối đã mở sẵn. Mở kết nối MỚI tới Redis không trả lời thì do connect-timeout quyết định
    //    (mặc định Lettuce 10 s). Khó dựng một Redis "nuốt SYN" ổn định trong CI, nên kiểm giá trị client thực dùng.
    @Test
    void redis_client_gives_up_within_200ms_on_commands_and_on_connect() {
        LettuceClientConfiguration client = redisConnectionFactory.getClientConfiguration();

        assertThat(client.getCommandTimeout()).isEqualTo(Duration.ofMillis(200));
        assertThat(client.getClientOptions()).hasValueSatisfying(options ->
                assertThat(options.getSocketOptions().getConnectTimeout()).isEqualTo(Duration.ofMillis(200)));
    }

    // ---------- helpers ----------

    /** Chạy các task cùng lúc (chờ chung một vạch xuất phát), trả kết quả theo đúng thứ tự task. */
    private static <T> List<T> concurrently(List<Callable<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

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
