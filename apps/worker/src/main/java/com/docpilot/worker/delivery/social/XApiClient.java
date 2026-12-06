package com.docpilot.worker.delivery.social;

import com.docpilot.worker.delivery.DeliveryReceipt;

/** Posts to X. One attempt per call; retries are the Kafka error handler's job (F-09). */
public interface XApiClient {
    DeliveryReceipt postTweet(String content);
}
