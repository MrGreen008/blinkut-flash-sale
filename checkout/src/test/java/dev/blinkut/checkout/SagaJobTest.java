package dev.blinkut.checkout;

import static dev.blinkut.checkout.Orders.Status.*;
import static org.mockito.Mockito.*;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class SagaJobTest {
    @Test
    void timeoutNeverRetriesACharge() {
        var orders = mock(Orders.class);
        var partners = mock(Partners.class);
        var work = new Orders.Work(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), PENDING, true, UUID.randomUUID());
        new SagaJob(orders, partners).process(work);
        verify(orders).payment(work.id(), false);
        verifyNoInteractions(partners);
    }

    @Test
    void successfulPaymentAfterExpiryNeedsCompensation() {
        var orders = mock(Orders.class);
        var partners = mock(Partners.class);
        var work = new Orders.Work(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), CONFIRMING, false, UUID.randomUUID());
        when(partners.transition(work, "confirm")).thenReturn(Partners.Hold.EXPIRED);
        new SagaJob(orders, partners).process(work);
        verify(orders).advance(work, CANCELLING);
    }
}
