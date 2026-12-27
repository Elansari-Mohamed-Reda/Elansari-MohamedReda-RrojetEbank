package com.lumenbank.credit.event;

public interface CreditEventPublisher {

    void publish(CreditEvent event);
}
