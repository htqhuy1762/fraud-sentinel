package com.fraudsentinel.scoring.rule;

import com.fraudsentinel.scoring.domain.Stage;
import com.fraudsentinel.scoring.domain.Transaction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

@Component
public class RuleEngine {

    private static final Logger log = LoggerFactory.getLogger(RuleEngine.class);

    private final List<Rule<?>> rules;
    private final RuleConfigProvider configs;

    public RuleEngine(List<Rule<?>> rules, RuleConfigProvider configs) {
        this.rules = rules;
        this.configs = configs;
        log.info("Loaded {} rules: {}", rules.size(), rules.stream().map(Rule::code).toList());
    }

    public List<RuleResult> evaluate(Transaction txn, Set<Stage> stages) {
        List<RuleResult> hits = new ArrayList<>();
        for (Rule<?> rule : rules) {
            if (Collections.disjoint(rule.stages(), stages)) continue;   // rule không thuộc giai đoạn này
            RuleConfig cfg = configs.get(rule.code());
            if (cfg == null || !cfg.enabled()) continue;
            try {
                RuleResult result = run(rule, txn, cfg);
                if (result.hit()) hits.add(result);
            } catch (DataAccessException e) {
                // Hạ tầng (Redis timeout / mất kết nối) lỗi: dự kiến được, bỏ qua rule. Không in stack trace
                // vì khi Redis sập, mỗi giao dịch × mỗi rule dùng Redis sẽ in thêm vài chục dòng giống hệt nhau.
                log.warn("Rule {} skipped for txn {}: {}: {}", rule.code(), txn.txnId(),
                        e.getClass().getSimpleName(), e.getMostSpecificCause().getMessage());
            } catch (Exception e) {
                // Lỗi khác là bug của rule: vẫn bỏ qua để không hỏng cả lần chấm, nhưng giữ stack trace để sửa
                log.error("Rule {} failed for txn {}", rule.code(), txn.txnId(), e);
            }
        }
        return hits;
    }

    // Helper generic để "bắt" kiểu P của từng rule, ép params về đúng kiểu
    private <P> RuleResult run(Rule<P> rule, Transaction txn, RuleConfig cfg) {
        return rule.evaluate(txn, rule.paramsType().cast(cfg.params()), cfg.score());
    }
}