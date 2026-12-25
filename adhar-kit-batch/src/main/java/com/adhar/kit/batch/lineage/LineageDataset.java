package com.adhar.kit.batch.lineage;

import javax.sql.DataSource;
import java.net.URI;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * A dataset a kit reader reads or a kit writer writes, named the way OpenLineage names it
 * (design 0025 §5.11, D11): a JDBC table as namespace {@code postgresql://<host>:<port>} and name
 * {@code <db>.<schema>.<table>}, an S3 prefix as namespace {@code s3://<bucket>} and name
 * {@code <prefix>}.
 *
 * <p>A JDBC table's name needs the database's address, which only a connection knows, so it is
 * resolved the first time lineage asks (on the lineage thread, never the run's) and remembered.
 * A table whose database cannot be reached is left out of the event rather than guessed.</p>
 *
 * @author Adhar Platform Team
 * @since 0.1.0
 */
public final class LineageDataset {

    private final String description;
    private final Supplier<Name> resolver;
    private volatile Name resolved;

    private LineageDataset(String description, Supplier<Name> resolver) {
        this.description = description;
        this.resolver = resolver;
    }

    /**
     * @param dataSource the database
     * @param table      the table, optionally schema-qualified; unqualified, the connection's schema
     * @return the table as a dataset
     */
    public static LineageDataset jdbc(DataSource dataSource, String table) {
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(table, "table");
        return new LineageDataset("table " + table, () -> {
            try (Connection connection = dataSource.getConnection()) {
                String schema = table.contains(".") ? table.substring(0, table.indexOf('.')) : connection.getSchema();
                String name = table.contains(".") ? table.substring(table.indexOf('.') + 1) : table;
                return jdbcName(connection.getMetaData().getURL(), connection.getCatalog(), schema, name);
            } catch (SQLException ex) {
                throw new IllegalStateException("cannot read the address of the database of " + table + ": "
                        + ex.getMessage(), ex);
            }
        });
    }

    /**
     * @param bucket the bucket
     * @param path   the prefix or object key read or written
     * @return the objects as a dataset
     */
    public static LineageDataset s3(String bucket, String path) {
        Objects.requireNonNull(bucket, "bucket");
        Name name = new Name("s3://" + bucket, path == null ? "" : stripSlashes(path));
        return new LineageDataset("s3://" + bucket + "/" + name.name(), () -> name);
    }

    /**
     * @param namespace an OpenLineage dataset namespace
     * @param name      the dataset's name in it
     * @return the dataset, as named
     */
    public static LineageDataset named(String namespace, String name) {
        Name named = new Name(Objects.requireNonNull(namespace, "namespace"), Objects.requireNonNull(name, "name"));
        return new LineageDataset(namespace + "/" + name, () -> named);
    }

    /**
     * Names a table from its JDBC URL: {@code jdbc:postgresql://host[:port]/db?...} becomes
     * namespace {@code postgresql://host:port} (5432 when the URL names no port) and name
     * {@code db.schema.table}, schema and table in lower case as PostgreSQL folds them. Any other
     * URL keeps its scheme and address the same way, or, when it has none ({@code jdbc:h2:mem:x}),
     * is the namespace whole.
     */
    static Name jdbcName(String url, String catalog, String schema, String table) {
        String bare = url.startsWith("jdbc:") ? url.substring(5) : url;
        int query = indexOfAny(bare, '?', ';');
        if (query >= 0) {
            bare = bare.substring(0, query);
        }
        String scheme = bare.contains(":") ? bare.substring(0, bare.indexOf(':')) : bare;
        String qualified = (schema == null || schema.isBlank() ? "" : schema + ".") + table;
        if ("postgresql".equalsIgnoreCase(scheme)) {
            // The kit's builders take plain, unquoted identifiers, which PostgreSQL folds to lower case.
            qualified = qualified.toLowerCase(Locale.ROOT);
        }
        try {
            URI uri = URI.create(bare);
            if (uri.getHost() != null) {
                int port = uri.getPort() > 0 ? uri.getPort() : defaultPort(scheme);
                String database = uri.getPath() == null ? "" : stripSlashes(uri.getPath());
                if (database.isEmpty() && catalog != null) {
                    database = catalog;
                }
                String namespace = scheme.toLowerCase(Locale.ROOT) + "://" + uri.getHost() + (port > 0 ? ":" + port : "");
                return new Name(namespace, database.isEmpty() ? qualified : database + "." + qualified);
            }
        } catch (IllegalArgumentException ignored) {
            // not a hierarchical URL: name it by the whole of it
        }
        return new Name(bare, qualified);
    }

    private static int defaultPort(String scheme) {
        return switch (scheme.toLowerCase(Locale.ROOT)) {
            case "postgresql" -> 5432;
            case "mysql", "mariadb" -> 3306;
            default -> -1;
        };
    }

    private static int indexOfAny(String value, char first, char second) {
        int a = value.indexOf(first);
        int b = value.indexOf(second);
        return a < 0 ? b : (b < 0 ? a : Math.min(a, b));
    }

    private static String stripSlashes(String path) {
        String stripped = path;
        while (stripped.startsWith("/")) {
            stripped = stripped.substring(1);
        }
        while (stripped.endsWith("/")) {
            stripped = stripped.substring(0, stripped.length() - 1);
        }
        return stripped;
    }

    /**
     * @return the dataset's OpenLineage name, resolved once
     * @throws IllegalStateException when it cannot be resolved (it is tried again next time)
     */
    public Name name() {
        Name name = resolved;
        if (name == null) {
            name = resolver.get();
            resolved = name;
        }
        return name;
    }

    @Override
    public String toString() {
        return description;
    }

    /**
     * An OpenLineage dataset name.
     *
     * @param namespace where the dataset lives, e.g. {@code postgresql://db:5432}
     * @param name      the dataset within it, e.g. {@code orders.public.order_lines}
     */
    public record Name(String namespace, String name) {

        @Override
        public String toString() {
            return namespace + "/" + name;
        }
    }
}
