// SPDX-License-Identifier: GPL-3.0-or-later WITH AdditionRef-HMCL
package xin.yanyuge.launcher;

import org.jetbrains.annotations.NotNullByDefault;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/// Bounded HTTP transport for launcher and server pack metadata on worker threads.
@NotNullByDefault
public final class MetadataRequest {
    /// Non-success response without the requested address or response body.
    @NotNullByDefault
    public static final class HttpFailure extends IOException {
        /// Numeric HTTP response code.
        public final int status;

        /// Retain a diagnostic for logs independently of user-facing messages.
        private HttpFailure(String operation, int status) {
            super(operation + " HTTP " + status);
            this.status = status;
        }
    }

    /// No redirects, including redirects to other paths on the same host.
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(Duration.ofSeconds(3)).build();

    /// Identifies the caller in transport errors.
    private final String operation;

    /// Keeps error messages specific to the requesting service.
    public MetadataRequest(String operation) {
        this.operation = operation;
    }

    /// Waits for the entire bounded response, cancelling stalled or interrupted requests.
    public byte[] read(URI uri, int limit, long deadline) throws IOException, InterruptedException {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0)
            throw new HttpTimeoutException(operation + " check timed out");
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofNanos(remaining))
                .header("Cache-Control", "no-cache").build();
        var pending = HTTP.sendAsync(request, info -> info.statusCode() == 200
                ? new LimitedBody(limit) : HttpResponse.BodySubscribers.replacing(new byte[0]));
        try {
            var response = pending.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            if (response.statusCode() != 200)
                throw new HttpFailure(operation, response.statusCode());
            return response.body();
        } catch (TimeoutException e) {
            throw new HttpTimeoutException(operation + " check timed out");
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException cause)
                throw cause;
            throw new IOException(operation + " request failed", e.getCause());
        } finally {
            pending.cancel(true);
        }
    }

    /// Bounds chunked and fixed-length bodies before the JDK accumulator retains their buffers.
    @NotNullByDefault
    private final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        /// Standard JDK accumulator handles completion and demand.
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();

        /// Bytes still allowed for this request.
        private int remaining;

        /// Sets the per-response limit.
        LimitedBody(int limit) {
            remaining = limit;
        }

        /// Exposes the JDK accumulator's completion stage.
        @Override
        public CompletionStage<byte[]> getBody() {
            return delegate.getBody();
        }

        /// Retains the subscription for immediate cancellation on overflow.
        private @Nullable Flow.Subscription subscription;

        /// Forwards subscription demand.
        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        /// Rejects the entire batch if it would exceed the remaining budget.
        @Override
        public void onNext(List<ByteBuffer> buffers) {
            for (ByteBuffer buffer : buffers) {
                remaining -= buffer.remaining();
                if (remaining < 0) {
                    Objects.requireNonNull(subscription).cancel();
                    delegate.onError(new IOException(operation + " response too large"));
                    return;
                }
            }
            delegate.onNext(buffers);
        }

        /// Propagates transport failures.
        @Override
        public void onError(Throwable error) {
            delegate.onError(error);
        }

        /// Completes the accumulated response.
        @Override
        public void onComplete() {
            delegate.onComplete();
        }
    }
}
