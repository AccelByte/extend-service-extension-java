// Copyright (c) 2023 AccelByte Inc. All Rights Reserved.
// This is licensed software from AccelByte Inc, for limitations
// and restrictions contact your company contract manager.

package main

import (
	"bytes"
	"context"
	"encoding/json"
	common "extend-grpc-gateway/pkg/common"
	"extend-grpc-gateway/pkg/observability"
	"flag"
	"fmt"
	"log"
	"log/slog"
	"net/http"
	_ "net/http/pprof"
	"os"
	"os/signal"
	"path/filepath"
	"syscall"
	"time"

	_ "golang.org/x/net/trace"

	"github.com/go-openapi/loads"
	"github.com/golang/glog"
	"go.opentelemetry.io/contrib/instrumentation/net/http/otelhttp"
)

var (
	grpcAddr        = flag.String("grpc-addr", "localhost:6565", "listen grpc address")
	gatewayHttpPort = flag.Int("http-port", 8000, "listen http port")
	// The gateway runs in the same container as the Java gRPC server and reports the same
	// service.name, so a REST request and the gRPC call it becomes appear as one service.
	serviceName = common.GetEnv("OTEL_SERVICE_NAME", "extend-app-service-extension")
	appVersion  = common.GetEnv("APP_VERSION", "dev")
	logLevelStr = common.GetEnv("LOG_LEVEL", "info")
	logFormat   = common.GetEnv("LOG_FORMAT", "json")
	basePath    = common.GetBasePath()
)

func newGRPCGatewayHTTPServer(
	addr string, handler http.Handler, logger *slog.Logger, swaggerDir string,
) *http.Server {
	// Create a new ServeMux
	mux := http.NewServeMux()

	// Add the gRPC-Gateway handler
	mux.Handle("/", handler)

	// Serve Swagger UI and JSON
	serveSwaggerUI(mux)
	serveSwaggerJSON(mux, swaggerDir)

	loggedMux := loggingMiddleware(logger, mux)

	// otelhttp gives the gateway's HTTP hop a SERVER span and continues a trace from the
	// caller's W3C or B3 headers. It wraps loggedMux so the span is already in the request
	// context when loggingMiddleware logs the trace_id.
	tracedMux := otelhttp.NewHandler(loggedMux, "extend-gateway")

	// Add CORS middleware as the outermost layer so that browser preflight
	// (OPTIONS) requests are answered here before reaching the gateway mux.
	// It is inert unless CORS_ENABLED=true, so behavior is unchanged by default.
	corsConfig := common.LoadCORSConfigFromEnv()
	corsHandler := common.NewCORSMiddleware(corsConfig, logger)(tracedMux)
	if corsConfig.Active() {
		logger.Info("CORS enabled",
			"allowedOrigins", corsConfig.AllowedOrigins,
			"allowCredentials", corsConfig.AllowCredentials)
	}

	return &http.Server{
		Addr:     addr,
		Handler:  corsHandler,
		ErrorLog: log.New(os.Stderr, "httpSrv: ", log.LstdFlags), // Configure the logger for the HTTP server
	}
}

func loggingMiddleware(logger *slog.Logger, next http.Handler) http.Handler {
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		start := time.Now()
		next.ServeHTTP(w, r)
		duration := time.Since(start)
		// InfoContext adds the request's trace_id and span_id to the line.
		logger.InfoContext(r.Context(), "HTTP request",
			"method", r.Method,
			"path", r.URL.Path,
			"duration", duration,
		)
	})
}

func serveSwaggerUI(mux *http.ServeMux) {
	swaggerUIDir := "third_party/swagger-ui"
	fileServer := http.FileServer(http.Dir(swaggerUIDir))
	swaggerUiPath := fmt.Sprintf("%s/apidocs/", basePath)
	mux.Handle(swaggerUiPath, http.StripPrefix(swaggerUiPath, fileServer))
}

func serveSwaggerJSON(mux *http.ServeMux, swaggerDir string) {
	fileHandler := http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		swagger, err := loads.Spec(filepath.Join(swaggerDir, "service.swagger.json"))
		if err != nil {
			http.Error(w, "Error parsing Swagger JSON file", http.StatusInternalServerError)
			return
		}

		// Update the base path
		swagger.Spec().BasePath = basePath

		updatedSwagger, err := swagger.Spec().MarshalJSON()
		if err != nil {
			http.Error(w, "Error serializing updated Swagger JSON", http.StatusInternalServerError)
			return
		}
		var prettySwagger bytes.Buffer
		err = json.Indent(&prettySwagger, updatedSwagger, "", "  ")
		if err != nil {
			http.Error(w, "Error formatting updated Swagger JSON", http.StatusInternalServerError)
			return
		}

		_, err = w.Write(prettySwagger.Bytes())
		if err != nil {
			http.Error(w, "Error writing Swagger JSON response", http.StatusInternalServerError)
			return
		}
	})
	apidocsPath := fmt.Sprintf("%s/apidocs/api.json", basePath)
	mux.Handle(apidocsPath, fileHandler)
}

func main() {
	flag.Parse()
	defer glog.Flush()

	logger := observability.InitLogging(logFormat, logLevelStr)
	logger.Info("starting gRPC-Gateway", "port", *gatewayHttpPort, "basePath", basePath)

	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()

	// Tracing never blocks boot: InitTracing starts the gateway normally with tracing disabled
	// when no OTLP endpoint is configured.
	shutdownTracing, err := observability.InitTracing(ctx, serviceName, appVersion, observability.AppTypeServiceExtension, common.GetEnv("AB_NAMESPACE", ""))
	if err != nil {
		logger.WarnContext(ctx, "tracing disabled", slog.String("error", err.Error()))
	}
	defer func() {
		shutdownCtx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		if err := shutdownTracing(shutdownCtx); err != nil {
			logger.WarnContext(shutdownCtx, "tracing shutdown failed", slog.String("error", err.Error()))
		}
	}()

	// Create a new HTTP server for the gRPC-Gateway
	grpcGateway, err := common.NewGateway(ctx, *grpcAddr, basePath)
	if err != nil {
		logger.Error("failed to create gRPC-Gateway", "error", err)
		os.Exit(1)
	}

	// Start the gRPC-Gateway HTTP server
	go func() {
		swaggerDir := "apidocs" // Path to swagger directory
		grpcGatewayHTTPServer := newGRPCGatewayHTTPServer(fmt.Sprintf(":%d", *gatewayHttpPort), grpcGateway, logger, swaggerDir)
		if err := grpcGatewayHTTPServer.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			logger.Error("failed to run gRPC-Gateway HTTP server", "error", err)
			os.Exit(1)
		}
	}()

	logger.Info("gRPC-Gateway started")

	ctx, stop := signal.NotifyContext(ctx, os.Interrupt, syscall.SIGTERM)
	defer stop()
	<-ctx.Done()
	logger.Info("signal received")
}
