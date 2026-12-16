package com.fraudsentinel.scoring.blacklist;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Độ dài khớp cột blacklist_entry.
 * @param ttlHours tùy chọn; null = chặn vĩnh viễn
 */
public record AddBlacklistRequest(@NotNull BlacklistType type,
                                  @NotBlank @Size(max = 64) String value,
                                  @NotBlank @Size(max = 500) String reason,
                                  @Positive Integer ttlHours) {}
