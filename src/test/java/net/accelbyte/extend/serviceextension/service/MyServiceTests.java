// Copyright (c) 2026 AccelByte Inc. All Rights Reserved.
// This is licensed software from AccelByte Inc, for limitations
// and restrictions contact your company contract manager.

package net.accelbyte.extend.serviceextension.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.sdk.testing.junit5.OpenTelemetryExtension;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.util.ArrayList;
import java.util.List;
import net.accelbyte.extend.serviceextension.CreateOrUpdateGuildProgressRequest;
import net.accelbyte.extend.serviceextension.CreateOrUpdateGuildProgressResponse;
import net.accelbyte.extend.serviceextension.GetGuildProgressRequest;
import net.accelbyte.extend.serviceextension.GetGuildProgressResponse;
import net.accelbyte.extend.serviceextension.GuildProgress;
import net.accelbyte.extend.serviceextension.observability.Telemetry;
import net.accelbyte.extend.serviceextension.storage.Storage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;

public class MyServiceTests {

    @RegisterExtension
    static final OpenTelemetryExtension otel = OpenTelemetryExtension.create();

    /** Records what the service sends to the caller. */
    static final class Recorder<T> implements StreamObserver<T> {
        final List<T> values = new ArrayList<>();
        Throwable error;

        @Override
        public void onNext(T value) {
            values.add(value);
        }

        @Override
        public void onError(Throwable t) {
            error = t;
        }

        @Override
        public void onCompleted() {}
    }

    static final class FakeStorage implements Storage {
        Exception failure;

        @Override
        public GuildProgress getGuildProgress(String namespace, String key) throws Exception {
            if (failure != null) {
                throw failure;
            }
            return GuildProgress.newBuilder().setGuildId("guild-1").setNamespace(namespace).build();
        }

        @Override
        public GuildProgress saveGuildProgress(String namespace, String key, GuildProgress value) throws Exception {
            if (failure != null) {
                throw failure;
            }
            return value;
        }
    }

    @Test
    void createOrUpdateRecordsTheGuildOnItsSpan() {
        Recorder<CreateOrUpdateGuildProgressResponse> response = new Recorder<>();

        new MyService("mygame", new FakeStorage()).createOrUpdateGuildProgress(
                CreateOrUpdateGuildProgressRequest.newBuilder()
                        .setGuildProgress(GuildProgress.newBuilder()
                                .setGuildId("guild-1")
                                .putObjectives("kills", 3)
                                .putObjectives("wins", 1))
                        .build(),
                response);

        assertNull(response.error);
        SpanData span = otel.getSpans().get(0);
        assertEquals("GuildService.CreateOrUpdateGuildProgress", span.getName());
        assertEquals("CreateOrUpdateGuildProgress", span.getAttributes().get(Telemetry.EXTEND_OPERATION));
        assertEquals("guild-1", span.getAttributes().get(Telemetry.GUILD_ID));
        assertEquals(2L, span.getAttributes().get(Telemetry.GUILD_OBJECTIVE_COUNT));
    }

    @Test
    void aStorageFailureIsAnInternalError() {
        FakeStorage storage = new FakeStorage();
        storage.failure = new RuntimeException("cloudsave unavailable");
        Recorder<GetGuildProgressResponse> response = new Recorder<>();

        new MyService("mygame", storage).getGuildProgress(
                GetGuildProgressRequest.newBuilder().setGuildId("guild-1").build(), response);

        assertNotNull(response.error);
        assertEquals(Status.Code.INTERNAL, Status.fromThrowable(response.error).getCode());
        assertEquals(0, response.values.size());
        SpanData span = otel.getSpans().get(0);
        assertEquals("GuildService.GetGuildProgress", span.getName());
        // The storage layer reports the error on its own span; the service span is not marked again.
        assertEquals(StatusCode.UNSET, span.getStatus().getStatusCode());
    }
}
