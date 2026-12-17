package com.example.volcfaas;

/** 一次函数调用的事件（订单通知） */
public final class Event {
    public final long id;
    public final String userId;
    public final String orderId;
    public final int amountCents;

    public Event(long id, String userId, String orderId, int amountCents) {
        this.id = id;
        this.userId = userId;
        this.orderId = orderId;
        this.amountCents = amountCents;
    }
}
