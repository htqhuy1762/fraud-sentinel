package com.fraudsentinel.scoring.domain;

/** Phát ra khi analyst kết luận một alert là gian lận thật. */
public record FraudConfirmedEvent(Long alertId, String accountId, String receiverAccount,
                                  String deviceId, String ip, String confirmedBy) {}
