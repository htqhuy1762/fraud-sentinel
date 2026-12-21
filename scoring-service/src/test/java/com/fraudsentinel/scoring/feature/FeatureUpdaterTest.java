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

    private final List<String> knownDevices = new ArrayList<>();
    private final List<String> deviceAccounts = new ArrayList<>();
    private RuntimeException knownDeviceFailure;
    private RuntimeException deviceAccountsFailure;

    private final FeatureUpdater updater = new FeatureUpdater(new DeviceHistory() {
        @Override
        public boolean isKnown(String accountId, String deviceId, Instant at) {
            throw new AssertionError("updater chỉ được ghi, không cần đọc");
        }

        @Override
        public void recordUse(String accountId, String deviceId, Instant at) {
            if (knownDeviceFailure != null) {
                throw knownDeviceFailure;
            }
            knownDevices.add(accountId + "|" + deviceId + "|" + at);
        }
    }, new DeviceAccounts() {
        @Override
        public long countIncluding(String deviceId, String accountId, Instant at) {
            throw new AssertionError("updater chỉ được ghi, không cần đọc");
        }

        @Override
        public void recordUse(String deviceId, String accountId, Instant at) {
            if (deviceAccountsFailure != null) {
                throw deviceAccountsFailure;
            }
            deviceAccounts.add(deviceId + "|" + accountId + "|" + at);
        }
    });

    private static TransactionCompletedEvent event(String device, TxnStatus status) {
        Transaction txn = new Transaction("T1", "ACC1", new BigDecimal("20000000"), "VND",
                "MOBILE", "RCV1", device, "1.1.1.1", AT);
        return new TransactionCompletedEvent(txn, Decision.REVIEW, status);
    }

    @Test
    void executed_transaction_updates_both_features_at_event_time() {
        updater.onCompleted(event("DEV1", TxnStatus.EXECUTED));

        assertThat(knownDevices).containsExactly("ACC1|DEV1|" + AT);
        assertThat(deviceAccounts).containsExactly("DEV1|ACC1|" + AT);
    }

    // Bị chặn: thiết bị không được thành "quen", nhưng tài khoản vẫn bị tính là đã dùng thiết bị
    @Test
    void declined_transaction_counts_for_device_accounts_but_not_as_known_device() {
        updater.onCompleted(event("DEV1", TxnStatus.DECLINED));

        assertThat(knownDevices).isEmpty();
        assertThat(deviceAccounts).containsExactly("DEV1|ACC1|" + AT);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void missing_device_is_not_recorded(String device) {
        updater.onCompleted(event(device, TxnStatus.EXECUTED));

        assertThat(knownDevices).isEmpty();
        assertThat(deviceAccounts).isEmpty();
    }

    // Redis lỗi: không làm hỏng luồng monitoring, chỉ một dòng WARN không stack trace (Invariant 4)
    @Test
    void infrastructure_failure_is_one_warn_line_and_does_not_stop_the_other_feature(CapturedOutput output) {
        knownDeviceFailure = new QueryTimeoutException("Redis command timed out",
                new RuntimeException("Command timed out after 200 millisecond(s)"));

        updater.onCompleted(event("DEV1", TxnStatus.EXECUTED));

        assertThat(deviceAccounts).hasSize(1);
        assertThat(output.getAll())
                .contains("WARN")
                .contains("Feature update skipped (known device) for txn T1: QueryTimeoutException: "
                        + "Command timed out after 200 millisecond(s)")
                .doesNotContain("\tat ");
    }

    // Lỗi khác là bug: phải ném ra để consumer retry rồi đưa message vào DLT, không nuốt im lặng
    @Test
    void other_failures_propagate() {
        deviceAccountsFailure = new IllegalStateException("boom");

        assertThatThrownBy(() -> updater.onCompleted(event("DEV1", TxnStatus.EXECUTED)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("boom");
    }
}
