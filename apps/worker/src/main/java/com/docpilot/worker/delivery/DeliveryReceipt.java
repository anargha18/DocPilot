package com.docpilot.worker.delivery;

/**
 * What a provider returned for one send.
 *
 * @param externalId the provider's message/post id
 * @param simulated  nothing reached the real platform (X simulator, finding F-20); shown as such in the API and UI
 */
public record DeliveryReceipt(String externalId, boolean simulated) {

    public static DeliveryReceipt real(String externalId) {
        return new DeliveryReceipt(externalId, false);
    }

    public static DeliveryReceipt simulated(String externalId) {
        return new DeliveryReceipt(externalId, true);
    }
}
