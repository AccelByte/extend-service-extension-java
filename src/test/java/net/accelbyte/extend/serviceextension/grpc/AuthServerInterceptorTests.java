// Copyright (c) 2026 AccelByte Inc. All Rights Reserved.
// This is licensed software from AccelByte Inc, for limitations
// and restrictions contact your company contract manager.

package net.accelbyte.extend.serviceextension.grpc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerInterceptors;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import io.grpc.stub.MetadataUtils;
import io.grpc.stub.StreamObserver;
import java.util.concurrent.atomic.AtomicBoolean;
import net.accelbyte.extend.serviceextension.CreateOrUpdateGuildProgressRequest;
import net.accelbyte.extend.serviceextension.CreateOrUpdateGuildProgressResponse;
import net.accelbyte.extend.serviceextension.GuildProgress;
import net.accelbyte.extend.serviceextension.ServiceGrpc;
import net.accelbyte.sdk.core.AccelByteSDK;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;

public class AuthServerInterceptorTests {

    private static final String TOKEN = "eyJhbGciOiJSUzI1NiJ9.secret-token";
    private static final Metadata.Key<String> AUTHORIZATION =
            Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER);

    private final AtomicBoolean serviceCalled = new AtomicBoolean();
    private final Logger log = (Logger) LoggerFactory.getLogger(AuthServerInterceptor.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
    private Server server;
    private ManagedChannel channel;

    @BeforeEach
    void start() throws Exception {
        AccelByteSDK sdk = mock(AccelByteSDK.class);
        when(sdk.validateToken(any(), any())).thenReturn(false);
        AuthServerInterceptor interceptor =
                new AuthServerInterceptor("mygame", sdk, new ProtoPermissionExtractor());
        ReflectionTestUtils.setField(interceptor, "enabled", true);

        ServiceGrpc.ServiceImplBase service = new ServiceGrpc.ServiceImplBase() {
            @Override
            public void createOrUpdateGuildProgress(CreateOrUpdateGuildProgressRequest request,
                    StreamObserver<CreateOrUpdateGuildProgressResponse> responseObserver) {
                serviceCalled.set(true);
                responseObserver.onNext(CreateOrUpdateGuildProgressResponse.getDefaultInstance());
                responseObserver.onCompleted();
            }
        };

        String name = InProcessServerBuilder.generateName();
        server = InProcessServerBuilder.forName(name).directExecutor()
                .addService(ServerInterceptors.intercept(service, interceptor))
                .build().start();
        channel = InProcessChannelBuilder.forName(name).directExecutor().build();

        log.setLevel(Level.DEBUG);
        logs.start();
        log.addAppender(logs);
    }

    @AfterEach
    void stop() {
        log.detachAppender(logs);
        channel.shutdownNow();
        server.shutdownNow();
    }

    @Test
    void anUnauthorizedCallNeverReachesTheService() {
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "Bearer " + TOKEN);
        ServiceGrpc.ServiceBlockingStub stub = ServiceGrpc.newBlockingStub(channel)
                .withInterceptors(MetadataUtils.newAttachHeadersInterceptor(headers));

        StatusRuntimeException error = assertThrows(StatusRuntimeException.class,
                () -> stub.createOrUpdateGuildProgress(CreateOrUpdateGuildProgressRequest.newBuilder()
                        .setGuildProgress(GuildProgress.newBuilder().setGuildId("guild-1"))
                        .build()));

        assertEquals(Status.Code.UNAUTHENTICATED, error.getStatus().getCode());
        assertFalse(serviceCalled.get(), "the service method ran for an unauthorized call");
        Metadata trailers = Status.trailersFromThrowable(error);
        assertNull(trailers == null ? null : trailers.get(AUTHORIZATION),
                "the caller's token was sent back in the trailers");

        long warnings = logs.list.stream().filter(e -> e.getLevel() == Level.WARN).count();
        long errors = logs.list.stream().filter(e -> e.getLevel() == Level.ERROR).count();
        assertEquals(1, warnings, "a rejected token is logged once, at WARN");
        assertEquals(0, errors);
        logs.list.forEach(e -> assertFalse(e.getFormattedMessage().contains(TOKEN)
                || e.getMDCPropertyMap().values().stream().anyMatch(v -> v.contains(TOKEN)),
                "the access token was logged: " + e.getFormattedMessage()));
    }
}
