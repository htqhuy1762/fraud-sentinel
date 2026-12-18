package com.fraudsentinel.scoring.feature;

import com.fraudsentinel.scoring.domain.Decision;
import com.fraudsentinel.scoring.domain.Transaction;
import com.fraudsentinel.scoring.domain.TransactionCompletedEvent;
import com.fraudsentinel.scoring.domain.TxnStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@ExtendWith(OutputCaptureExtension.class)
class FeatureUpdaterTest {

    private static final Instant AT = Instant.parse("2026-12-16T03:00:00Z");

    private final List<String> recorded = new ArrayList<>();
    private RuntimeException failure;

    private final FeatureUpdater updater = new FeatureUpdater(new DeviceHistory() {
        @Override
        public boolean isKnown(String accountId, String deviceId, Instant at) {
            throw new AssertionError("updater chỉ được ghi, không cần đọc");
        }

        @Override
        public void recordUse(String accountId, String deviceId, Instant at) {
            if (failure != null) {
                throw failure;
            }
            recorded.add(accountId + "|" + deviceId + "|" + at);
        }
    });

    private static TransactionCompletedEvent event(String device, TxnStatus status) {
        Transaction txn = new Transaction("T1", "ACC1", new BigDecimal("20000000"), "VND",
                "MOBILE", "RCV1", device, "1.1.1.1", AT);
        return new TransactionCompletedEvent(txn, Decision.REVIEW, status);
    }

    @Test
    void executed_transaction_records_the_device_at_event_time() {
        updater.onCompleted(event("DEV1", TxnStatus.EXECUTED));

        assertThat(recorded).containsExactly("ACC1|DEV1|" + AT);
    }

    // Bị chặn rồi thử lại: thiết bị không được thành "quen" chỉ vì đã thử một lần
    @Test
    void declined_transaction_does_not_record_the_device() {
        updater.onCompleted(event("DEV1", TxnStatus.DECLINED));

        assertThat(recorded).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missing_device_is_not_recorded(String device) {
        updater.onCompleted(event(device, TxnStatus.EXECUTED));

        assertThat(recorded).isEmpty();
    }

    // Redis lỗi: không làm hỏng luồng monitoring, chỉ một dòng WARN không stack trace (Invariant 4)
    @Test
    void infrastructure_failure_is_swallowed_with_one_warn_line(CapturedOutput output) {
        failure = new QueryTimeoutException("Redis command timed out",
                new RuntimeException("Command timed out after 200 millisecond(s)"));

        updater.onCompleted(event("DEV1", TxnStatus.EXECUTED));

        assertThat(output.getAll())
                .contains("WARN")
                .contains("Feature update skipped for txn T1: QueryTimeoutException: "
                        + "Command timed out after 200 millisecond(s)")
                .doesNotContain("\tat ");
    }

    // Lỗi khác là bug: phải ném ra để consumer retry rồi đưa message vào DLT, không nuốt im lặng
    @Test
    void other_failures_propagate() {
        failure = new IllegalStateException("boom");

        assertThatThrownBy(() -> updater.onCompleted(event("DEV1", TxnStatus.EXECUTED)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }
}
