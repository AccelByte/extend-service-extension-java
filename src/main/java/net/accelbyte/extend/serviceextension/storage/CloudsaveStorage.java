package net.accelbyte.extend.serviceextension.storage;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.experimental.FieldNameConstants;
import lombok.extern.slf4j.Slf4j;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.context.Scope;
import net.accelbyte.extend.serviceextension.observability.Obs;
import net.accelbyte.extend.serviceextension.observability.Telemetry;
import net.accelbyte.extend.serviceextension.GuildProgress;
import net.accelbyte.sdk.api.cloudsave.models.ModelsGameRecordRequest;
import net.accelbyte.sdk.api.cloudsave.models.ModelsGameRecordAdminResponse;
import net.accelbyte.sdk.api.cloudsave.operations.admin_game_record.AdminGetGameRecordHandlerV1;
import net.accelbyte.sdk.api.cloudsave.operations.admin_game_record.AdminPostGameRecordHandlerV1;
import net.accelbyte.sdk.api.cloudsave.wrappers.AdminGameRecord;
import net.accelbyte.sdk.core.AccelByteSDK;

import java.util.Map;

@Slf4j
public class CloudsaveStorage implements Storage {

    private static final String DB_SYSTEM = "accelbyte.cloudsave";

    private static final String GUILD_PROGRESS_COLLECTION = "guild-progress";

    private final AdminGameRecord csStorage;

    private final ObjectMapper mapper;

    public CloudsaveStorage(AccelByteSDK sdk) {
        this.csStorage = new AdminGameRecord(sdk);
        mapper = new ObjectMapper();
    }

    @Override
    public GuildProgress getGuildProgress(String namespace, String key) throws Exception {
        Span span = Obs.startSpan("CloudsaveStorage.GetGuildProgress", SpanKind.CLIENT);
        try (Scope scope = span.makeCurrent()) {
            span.setAttribute(Telemetry.DB_SYSTEM_NAME, DB_SYSTEM);
            span.setAttribute(Telemetry.DB_OPERATION_NAME, "get");
            span.setAttribute(Telemetry.DB_COLLECTION_NAME, GUILD_PROGRESS_COLLECTION);

            AdminGetGameRecordHandlerV1 input = AdminGetGameRecordHandlerV1.builder()
                    .namespace(namespace)
                    .key(key)
                    .build();
            ModelsGameRecordAdminResponse response;
            try {
                response = csStorage.adminGetGameRecordHandlerV1(input);
            } catch (Exception e) {
                Obs.recordError(log, e, "cloudsave get guild progress failed");
                throw e;
            }
            try {
                CloudSaveModel model = mapper.convertValue(response.getValue(), CloudSaveModel.class);
                return model.toGuildProgress();
            } catch (RuntimeException e) {
                Obs.recordError(log, e, "failed to parse guild progress response");
                throw e;
            }
        } finally {
            span.end();
        }
    }

    @Override
    public GuildProgress saveGuildProgress(String namespace, String key, GuildProgress value) throws Exception {
        Span span = Obs.startSpan("CloudsaveStorage.SaveGuildProgress", SpanKind.CLIENT);
        try (Scope scope = span.makeCurrent()) {
            span.setAttribute(Telemetry.DB_SYSTEM_NAME, DB_SYSTEM);
            span.setAttribute(Telemetry.DB_OPERATION_NAME, "save");
            span.setAttribute(Telemetry.DB_COLLECTION_NAME, GUILD_PROGRESS_COLLECTION);
            span.setAttribute(Telemetry.GUILD_ID, value.getGuildId());

            CloudSaveModel cloudModel = new CloudSaveModel(value);
            AdminPostGameRecordHandlerV1 input = AdminPostGameRecordHandlerV1.builder()
                    .namespace(namespace)
                    .key(key)
                    .body(cloudModel)
                    .build();
            ModelsGameRecordAdminResponse response;
            try {
                response = csStorage.adminPostGameRecordHandlerV1(input);
            } catch (Exception e) {
                Obs.recordError(log, e, "cloudsave save guild progress failed");
                throw e;
            }
            try {
                CloudSaveModel model = mapper.convertValue(response.getValue(), CloudSaveModel.class);
                return model.toGuildProgress();
            } catch (RuntimeException e) {
                Obs.recordError(log, e, "failed to parse guild progress response");
                throw e;
            }
        } finally {
            span.end();
        }
    }

    @Data
    @EqualsAndHashCode(callSuper = true)
    @FieldNameConstants
    @NoArgsConstructor
    public static class CloudSaveModel extends ModelsGameRecordRequest {

        @JsonProperty
        private String guild_id;

        @JsonProperty
        private String namespace;

        @JsonProperty
        private Map<String, Integer> objectives;


        public CloudSaveModel(GuildProgress guildProgress) {
            guild_id = guildProgress.getGuildId();
            namespace = guildProgress.getNamespace();
            objectives = guildProgress.getObjectivesMap();
        }

        public GuildProgress toGuildProgress() {
            return GuildProgress.newBuilder()
                    .setGuildId(guild_id)
                    .setNamespace(namespace)
                    .putAllObjectives(objectives)
                    .build();
        }

    }
}
