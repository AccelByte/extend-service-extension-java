package net.accelbyte.extend.serviceextension.config;

import io.grpc.ServerBuilder;
import org.lognet.springboot.grpc.GRpcServerBuilderConfigurer;
import org.springframework.stereotype.Component;

@Component
public class GrpcServerConfig extends GRpcServerBuilderConfigurer {

    // The gateway forwards the caller's Authorization header as gRPC metadata. AGS access tokens
    // carry the user's permissions and can exceed gRPC's 8 KiB default, which would reject the call
    // before it reaches the service.
    static final int MAX_INBOUND_METADATA_SIZE = 64 * 1024;

    @Override
    public void configure(ServerBuilder<?> serverBuilder) {
        serverBuilder.maxInboundMetadataSize(MAX_INBOUND_METADATA_SIZE);
    }
}
