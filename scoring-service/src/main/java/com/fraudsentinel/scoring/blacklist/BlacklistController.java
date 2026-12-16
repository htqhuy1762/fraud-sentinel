package com.fraudsentinel.scoring.blacklist;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/v1/blacklist")
public class BlacklistController {

    private static final String ANALYST_HEADER = "X-Analyst-Id";

    private final BlacklistService service;

    public BlacklistController(BlacklistService service) {
        this.service = service;
    }

    /** Các mục chưa bị gỡ, mới nhất trước (tối đa 100). */
    @GetMapping
    public List<BlacklistEntryView> list() {
        return service.listActive();
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public BlacklistEntryView add(@RequestHeader(ANALYST_HEADER) String analyst,
                                  @Valid @RequestBody AddBlacklistRequest request) {
        return service.addManual(request.type(), request.value(), request.reason(), request.ttlHours(), analyst);
    }

    @DeleteMapping("/{id}")
    public BlacklistEntryView remove(@PathVariable Long id, @RequestHeader(ANALYST_HEADER) String analyst) {
        return service.remove(id, analyst);
    }
}
