package net.accelbyte.extend.serviceextension.service;

import io.grpc.Status;
import io.grpc.stub.StreamObserver;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.context.Scope;
import lombok.extern.slf4j.Slf4j;
import net.accelbyte.extend.serviceextension.*;
import net.accelbyte.sdk.core.AccelByteSDK;
import net.accelbyte.extend.serviceextension.observability.Obs;
import net.accelbyte.extend.serviceextension.observability.Telemetry;
import net.accelbyte.extend.serviceextension.storage.CloudsaveStorage;
import net.accelbyte.extend.serviceextension.storage.Storage;
import org.lognet.springboot.grpc.GRpcService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

@GRpcService
@Slf4j
public class MyService extends ServiceGrpc.ServiceImplBase {

    private final String namespace;

    private final Storage storage;

    @Autowired
    public MyService(
        @Value("${plugin.grpc.config.namespace}") String namespace,
        AccelByteSDK sdk
    ) {
        this(namespace, new CloudsaveStorage(sdk));
    }

    MyService(String namespace, Storage storage) {
        this.storage = storage;
        this.namespace = namespace;
        log.info("GuildService initialized");
    }

    @Override
    public void createOrUpdateGuildProgress(
        CreateOrUpdateGuildProgressRequest request, StreamObserver<CreateOrUpdateGuildProgressResponse> responseObserver
    ) {
        // Span name is [package.]Type.Method using the proto method name, identical across languages.
        Span span = Obs.startSpan("GuildService.CreateOrUpdateGuildProgress");
        try (Scope scope = span.makeCurrent()) {
            String guildId = request.getGuildProgress().getGuildId();
            span.setAttribute(Telemetry.EXTEND_OPERATION, "CreateOrUpdateGuildProgress");
            span.setAttribute(Telemetry.GUILD_ID, guildId);
            span.setAttribute(Telemetry.GUILD_OBJECTIVE_COUNT,
                    (long) request.getGuildProgress().getObjectivesCount());

            String guildProgressKey = String.format("guildProgress_%s", guildId);
            GuildProgress guildProgressValue = request.getGuildProgress();

            GuildProgress result;
            try {
                result = storage.saveGuildProgress(namespace, guildProgressKey, guildProgressValue);
            } catch (Exception e) {
                // The storage layer has already recorded and logged the error.
                responseObserver.onError(Status.INTERNAL
                        .withDescription("Error updating guild progress: " + e.getMessage())
                        .asRuntimeException());
                return;
            }

            responseObserver.onNext(CreateOrUpdateGuildProgressResponse.newBuilder()
                    .setGuildProgress(result)
                    .build());
            responseObserver.onCompleted();
        } finally {
            span.end();
        }
    }

    @Override
    public void getGuildProgress(
        GetGuildProgressRequest request, StreamObserver<GetGuildProgressResponse> responseObserver
    ) {
        Span span = Obs.startSpan("GuildService.GetGuildProgress");
        try (Scope scope = span.makeCurrent()) {
            span.setAttribute(Telemetry.EXTEND_OPERATION, "GetGuildProgress");
            span.setAttribute(Telemetry.GUILD_ID, request.getGuildId());

            String guildProgressKey = String.format("guildProgress_%s", request.getGuildId());

            GuildProgress result;
            try {
                result = storage.getGuildProgress(namespace, guildProgressKey);
            } catch (Exception e) {
                // The storage layer has already recorded and logged the error.
                responseObserver.onError(Status.INTERNAL
                        .withDescription("Error getting guild progress: " + e.getMessage())
                        .asRuntimeException());
                return;
            }

            responseObserver.onNext(GetGuildProgressResponse.newBuilder()
                    .setGuildProgress(result)
                    .build());
            responseObserver.onCompleted();
        } finally {
            span.end();
        }
    }

}