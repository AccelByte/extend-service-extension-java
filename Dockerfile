# gRPC gateway gen

FROM --platform=$BUILDPLATFORM rvolosatovs/protoc:v7.0.0 AS grpc-gateway-gen
WORKDIR /build
COPY gateway gateway
COPY src src
COPY proto.sh .
RUN sh proto.sh

# gRPC server builder

FROM --platform=$BUILDPLATFORM gradle:9.6.0-jdk17 AS grpc-server-builder
WORKDIR /build
COPY gradle gradle
COPY gradlew settings.gradle .
RUN sh gradlew wrapper -i
COPY *.gradle .
RUN sh gradlew dependencies -i
COPY src src
RUN sh gradlew build -i

# gRPC gateway builder

FROM --platform=$BUILDPLATFORM golang:1.26-alpine AS grpc-gateway-builder
# The golang image sets GOTOOLCHAIN=local, which fails the build when gateway/go.mod needs a
# newer Go than the image has (a dependency update can raise it). auto downloads that Go.
ENV GOTOOLCHAIN=auto
ARG TARGETOS
ARG TARGETARCH
WORKDIR /build
COPY gateway/go.mod gateway/go.sum .
RUN go mod download
COPY gateway/ .
RUN rm -rf pkg/pb
COPY --from=grpc-gateway-gen /build/gateway/pkg/pb pkg/pb
RUN GOOS=$TARGETOS GOARCH=$TARGETARCH \
        go build -o grpc-gateway .

# Extend Service Extension app

FROM public.ecr.aws/c0i0b4n8/accelbyte/base-images/amazoncoretto-21:1.0.4-alpine3.23
WORKDIR /app
COPY --from=grpc-server-builder /build/target/*.jar app.jar
COPY jars/aws-opentelemetry-agent.jar .
COPY --from=grpc-gateway-builder /build/grpc-gateway .
COPY --from=grpc-gateway-gen /build/gateway/apidocs apidocs
RUN rm -fv apidocs/permission.swagger.json
COPY gateway/third_party third_party
COPY wrapper.sh .
# gRPC gateway HTTP port, gRPC server port, and /metrics HTTP port
EXPOSE 8000 6565 8080
CMD ["sh", "/app/wrapper.sh"]
