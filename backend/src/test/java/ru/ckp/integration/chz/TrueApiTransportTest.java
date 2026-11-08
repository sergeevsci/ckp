package ru.ckp.integration.chz;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Flow;
import org.junit.jupiter.api.Test;

class TrueApiTransportTest {
    @Test
    void cancelsSubscriptionAsSoonAsCumulativeBytesExceedLimitAcrossBuffers() {
        TrueApiTransport.BoundedBodySubscriber subscriber = new TrueApiTransport.BoundedBodySubscriber(5);
        Flow.Subscription subscription = mock(Flow.Subscription.class);
        subscriber.onSubscribe(subscription);
        subscriber.onNext(List.of(bytes("ab"), bytes("cd")));
        assertFalse(subscriber.getBody().toCompletableFuture().isDone());
        subscriber.onNext(List.of(bytes("ef-secret")));
        verify(subscription).cancel();
        // Late publisher signals must not replace the size-limit failure with a partial body.
        subscriber.onComplete();
        CompletionException failure = assertThrows(CompletionException.class,
                () -> subscriber.getBody().toCompletableFuture().join());
        assertEquals("CHZ_RESPONSE_TOO_LARGE", failure.getCause().getMessage());
    }

    @Test
    void countsUtf8BytesRatherThanCharactersAndDecodesSplitCharactersAtExactLimit() {
        TrueApiTransport.BoundedBodySubscriber subscriber = new TrueApiTransport.BoundedBodySubscriber(4);
        Flow.Subscription subscription = mock(Flow.Subscription.class);
        subscriber.onSubscribe(subscription);
        byte[] text = "ЯЯ".getBytes(StandardCharsets.UTF_8);
        subscriber.onNext(List.of(ByteBuffer.wrap(text, 0, 1)));
        subscriber.onNext(List.of(ByteBuffer.wrap(text, 1, 3)));
        subscriber.onComplete();
        assertEquals("ЯЯ", subscriber.getBody().toCompletableFuture().join());
        verify(subscription, never()).cancel();
    }

    private static ByteBuffer bytes(String text) {
        return ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8));
    }
}
