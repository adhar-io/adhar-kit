package com.adhar.kit.batch.lineage;

import com.adhar.kit.batch.reader.S3ItemReaderBuilder;
import com.adhar.kit.batch.support.InMemoryS3Client;
import com.adhar.kit.batch.writer.S3ItemWriterBuilder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The names lineage gives jobs, datasets and the receiver (design 0025 §5.11, D11). */
class LineageNamingTest {

    record Row(long id) {
    }

    @Test
    @DisplayName("a PostgreSQL table is postgresql://<host>:<port>/<db>.<schema>.<table>, the port defaulted, the "
            + "connection's schema when the table names none, the URL's parameters dropped")
    void jdbc_names() {
        assertThat(LineageDataset.jdbcName("jdbc:postgresql://orders-db.acme.svc:5433/orders?sslmode=verify-full",
                "orders", "public", "ORDER_LINES").toString())
                .isEqualTo("postgresql://orders-db.acme.svc:5433/orders.public.order_lines");
        assertThat(LineageDataset.jdbcName("jdbc:postgresql://orders-db/orders", "orders", "sales", "lines"))
                .isEqualTo(new LineageDataset.Name("postgresql://orders-db:5432", "orders.sales.lines"));
        assertThat(LineageDataset.jdbcName("jdbc:h2:mem:batch;DB_CLOSE_DELAY=-1", "BATCH", "PUBLIC", "SOURCE_ITEMS"))
                .isEqualTo(new LineageDataset.Name("h2:mem:batch", "PUBLIC.SOURCE_ITEMS"));
    }

    @Test
    @DisplayName("the kit's S3 reader and writer record s3://<bucket>/<prefix>")
    void s3_names() {
        InMemoryS3Client s3 = new InMemoryS3Client("lake");
        Object reader = S3ItemReaderBuilder.<Row>of(s3, "lake").prefix("raw/orders/").jsonLines(Row.class).build();
        Object writer = S3ItemWriterBuilder.<String>of(s3, "lake").prefix("curated/orders").build();

        assertThat(LineageDatasets.component(reader).inputs()).singleElement()
                .extracting(dataset -> dataset.name().toString()).isEqualTo("s3://lake/raw/orders");
        assertThat(LineageDatasets.component(writer).outputs()).singleElement()
                .extracting(dataset -> dataset.name().toString()).isEqualTo("s3://lake/curated/orders");
    }

    @Test
    @DisplayName("the job is <ADHAR_BATCH_NAME>.<job> in OPENLINEAGE_NAMESPACE; without a BatchJob, the job alone "
            + "in namespace default")
    void job_names() {
        LineageSettings settings = LineageSettings.from(Map.of("OPENLINEAGE_URL", "http://om:8585",
                "OPENLINEAGE_NAMESPACE", "adhar/acme/core/dev", "ADHAR_BATCH_NAME", "nightly-orders",
                "spring.application.name", "orders-service")::get);
        assertThat(settings.namespace()).isEqualTo("adhar/acme/core/dev");
        assertThat(settings.jobName("ordersJob")).isEqualTo("nightly-orders.ordersJob");

        LineageSettings bare = LineageSettings.from(Map.of("OPENLINEAGE_URL", "http://om:8585")::get);
        assertThat(bare.namespace()).isEqualTo("default");
        assertThat(bare.jobName("ordersJob")).isEqualTo("ordersJob");
        assertThat(LineageSettings.from(Map.of("OPENLINEAGE_URL", "http://om:8585", "spring.application.name",
                "orders-service")::get).jobName("ordersJob")).isEqualTo("orders-service.ordersJob");
    }

    @Test
    @DisplayName("events go to OPENLINEAGE_URL + OPENLINEAGE_ENDPOINT, a path prefix kept; the client's default "
            + "endpoint when none is set")
    void receiver_address() {
        assertThat(target("http://openmetadata.adhar-system.svc.cluster.local:8585", "/api/v1/openlineage/lineage"))
                .isEqualTo("http://openmetadata.adhar-system.svc.cluster.local:8585/api/v1/openlineage/lineage");
        assertThat(target("http://marquez:5000", null)).isEqualTo("http://marquez:5000/api/v1/lineage");
        assertThat(target("https://gw.example/lineage/", "api/v1/lineage"))
                .isEqualTo("https://gw.example/lineage/api/v1/lineage");
        assertThat(target("https://gw.example/custom/receiver", null)).isEqualTo("https://gw.example/custom/receiver");
    }

    private static String target(String url, String endpoint) {
        return new LineageSettings(url, endpoint, "default", null, null).target().toString();
    }
}
