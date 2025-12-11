package org.ctolon;

import org.apache.hadoop.conf.Configuration;
import org.apache.hadoop.hbase.ClusterMetrics;
import org.apache.hadoop.hbase.HBaseConfiguration;
import org.apache.hadoop.hbase.ServerName;
import org.apache.hadoop.hbase.TableName;
import org.apache.hadoop.hbase.client.Admin;
import org.apache.hadoop.hbase.client.Connection;
import org.apache.hadoop.hbase.client.ConnectionFactory;
import org.apache.hadoop.hbase.RegionMetrics;
import org.apache.zookeeper.KeeperException;

import java.io.IOException;
import java.util.*;
import java.util.stream.Collectors;

/**
 * CLI tool:
 *
 * --tables=*
 *      All tables except system
 *
 * --tables=ns1:tbl1,ns1:tbl2
 *      comma seperated table list
 *
 * --threshold=0.95
 *      Locality threshold (0.0 - 1.0). Default: 1.0
 *
 * --mode=analyze | compact
 *      analyze: run only analyze without compaction
 *      compact: apply major compaction for low-locality regions
 *
 * --wait-seconds=60
 *      DEPRECATED DON'T USE IT
 */
public class HBaseLocalityCompactorCli {

    private enum Mode {
        ANALYZE,
        COMPACT
    }

    public static void main(String[] args) throws Exception {
        CliConfig cli = parseArgs(args);
        if (cli.showHelp) {
            printUsage();
            return;
        }

        System.out.println("=== HBase Locality Compactor CLI Params ===");
        System.out.println("Tables      : " + cli.tablesArg);
        System.out.println("Threshold   : " + cli.threshold);
        System.out.println("Mode        : " + cli.mode);
        // if (cli.mode == Mode.COMPACT) {
        //     System.out.println("Wait (sec)  : " + cli.waitSeconds);
        // }
        System.out.println();

        Configuration conf = HBaseConfiguration.create();
        conf.setInt("zookeeper.recovery.retry", 3);
        conf.setInt("hbase.client.retries.number", 3);

        Connection connection = null;
        Admin admin = null;
        try {

            System.out.println("Connecting to HBase...");
            connection = ConnectionFactory.createConnection(conf);

            System.out.println("Getting admin interface...");
            admin = connection.getAdmin();

            // Test connection by getting cluster status
            System.out.println("Testing connection...");
            admin.getClusterMetrics();
            System.out.println("Connection successful!\n");

            // 1) Get Hbase Table names
            List<TableName> tables = resolveTables(admin, cli.tablesArg);
            if (tables.isEmpty()) {
                System.err.println("No tables selected. Exiting.");
                return;
            }

            System.out.println("Selected tables:");
            tables.forEach(t -> System.out.println("  - " + t.getNameAsString()));
            System.out.println();

            // 2) Collect Region + locality (before)
            List<RegionLocalityInfo> allRegions = collectRegionLocalities(admin, tables);
            if (allRegions.isEmpty()) {
                System.out.println("FATAL! No regions found for selected tables.");
                return;
            }

            System.out.println("All regions (before):");
            allRegions.forEach(r ->
                    System.out.printf("  %s | %s | server=%s | locality=%.3f%n",
                            r.getTableName().getNameAsString(),
                            r.getRegionName(),
                            r.getServerName().getServerName(),
                            r.getLocalityBefore())
            );
            System.out.println();

            // 3) Filtering Low-locality regions by threshold
            List<RegionLocalityInfo> lowLocality = allRegions.stream()
                    .filter(r -> r.getLocalityBefore() < cli.threshold)
                    .collect(Collectors.toList());

            System.out.printf("Regions with locality < %.3f: %d%n",
                    cli.threshold, lowLocality.size());

            lowLocality.forEach(r ->
                    System.out.printf("  %s | %s | server=%s | locality=%.3f%n",
                            r.getTableName().getNameAsString(),
                            r.getRegionName(),
                            r.getServerName().getServerName(),
                            r.getLocalityBefore())
            );
            System.out.println();

            if (cli.mode == Mode.ANALYZE) {
                System.out.println("Mode=ANALYZE → No compaction will be triggered.");
                return;
            }

            // Mode = COMPACT
            if (lowLocality.isEmpty()) {
                System.out.println("No regions below threshold → nothing to compact. Exiting.");
                return;
            }

            // 4) Trigger Major compaction (async)
            triggerMajorCompactionOnRegions(admin, lowLocality);

            // 4.5) Waiting
            /*
            if (cli.waitSeconds > 0) {
                System.out.printf("Sleeping %d seconds to let compactions run...%n", cli.waitSeconds);
                Thread.sleep(cli.waitSeconds * 1000L);
            } else {
                System.out.println("No wait time configured; validation may read old locality values.");
            }

            // 5) Validation: localityAfter doldur
            refreshLocalityAfterCompaction(admin, lowLocality);

            System.out.println("\nValidation (before vs after):");
            lowLocality.forEach(r ->
                    System.out.printf("  %s | %s | before=%.3f | after=%.3f%n",
                            r.getTableName().getNameAsString(),
                            r.getRegionName(),
                            r.getLocalityBefore(),
                            r.getLocalityAfter())
            );
            */
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            if (isConnectionLoss(e)) {
                System.err.println("\nFATAL: Failed to connect to HBase after maximum retries.");
                e.printStackTrace(System.err);
                System.exit(2);
            }
            throw new RuntimeException("An Exception Occurred", e);
        } finally {
            if (admin != null) {
                try {
                    admin.close();
                } catch (IOException e) {
                    System.err.println("Failed to close admin: " + e.getMessage());
                }
            }
            if (connection != null) {
                try {
                    connection.close();
                } catch (IOException e) {
                    System.err.println("Failed to close connection: " + e.getMessage());
                }
            }
        }

    }

    // ------------------------------------------------------------------------
    // CLI parsing
    // ------------------------------------------------------------------------

    private static class CliConfig {
        String tablesArg = "*";     // "*" or "ns:t1,ns:t2"
        float threshold = 1.0f;
        Mode mode = Mode.ANALYZE;
        int waitSeconds = 60;
        boolean showHelp = false;
    }

    private static CliConfig parseArgs(String[] args) {
        CliConfig cfg = new CliConfig();

        if (args == null) {
            // no args → default config, but user might prefer usage
            return cfg;
        }

        for (String arg : args) {
            if (arg == null) continue;
            arg = arg.trim();
            if (arg.isEmpty()) continue;

            if ("--help".equals(arg) || "-h".equals(arg)) {
                cfg.showHelp = true;
                return cfg;
            }

            if (arg.startsWith("--tables=")) {
                cfg.tablesArg = arg.substring("--tables=".length()).trim();
            } else if (arg.startsWith("--threshold=")) {
                String v = arg.substring("--threshold=".length()).trim();
                try {
                    cfg.threshold = Float.parseFloat(v);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid threshold value: " + v, e);
                }
            } else if (arg.startsWith("--mode=")) {
                String v = arg.substring("--mode=".length()).trim().toLowerCase(Locale.ROOT);
                if ("analyze".equals(v)) {
                    cfg.mode = Mode.ANALYZE;
                } else if ("compact".equals(v)) {
                    cfg.mode = Mode.COMPACT;
                } else {
                    throw new IllegalArgumentException("Invalid mode: " + v + " (expected analyze|compact)");
                }
            } else if (arg.startsWith("--wait-seconds=")) {
                String v = arg.substring("--wait-seconds=".length()).trim();
                try {
                    cfg.waitSeconds = Integer.parseInt(v);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid wait-seconds value: " + v, e);
                }
            } else {
                throw new IllegalArgumentException("Unknown argument: " + arg);
            }
        }

        return cfg;
    }

    private static void printUsage() {
        System.out.println("Usage: java -jar compactor.jar [options]");
        System.out.println();
        System.out.println("Options:");
        System.out.println("  --tables=*");
        System.out.println("      All non-system tables.");
        System.out.println("  --tables=ns1:tbl1,ns1:tbl2");
        System.out.println("      Comma-separated list of tables (single table allowed).");
        System.out.println();
        System.out.println("  --threshold=<float>   Locality threshold (0.0 - 1.0). Default: 1.0");
        System.out.println("  --mode=analyze        Only analyze locality (no compaction).");
        System.out.println("  --mode=compact        Analyze + major compaction + validation.");
        System.out.println("  --wait-seconds=<int>  Wait time after compaction in seconds. Default: 60");
        System.out.println();
        System.out.println("Examples:");
        System.out.println("  java -jar compactor.jar --tables=* --threshold=1.0 --mode=analyze");
        System.out.println("  java -jar compactor.jar --tables=users:tbl1 --threshold=0.95 --mode=compact");
    }

    // ------------------------------------------------------------------------
    // HBase table / region / locality logic
    // ------------------------------------------------------------------------

    /**
     * Tabloları çözer:
     *  - "*" ise: tüm system olmayan tablolar
     *  - yoksa: virgüllü liste, TableName.valueOf ile parse edilir
     */
    private static List<TableName> resolveTables(Admin admin, String tablesArg) throws IOException {
        if (tablesArg == null || tablesArg.trim().isEmpty() || "*".equals(tablesArg.trim())) {
            TableName[] all = admin.listTableNames();
            List<TableName> result = new ArrayList<>();
            for (TableName t : all) {
                if (t.isSystemTable()) {
                    continue;
                }
                result.add(t);
            }
            return result;
        }

        String[] parts = tablesArg.split(",");
        List<TableName> result = new ArrayList<>();
        for (String part : parts) {
            String name = part.trim();
            if (name.isEmpty()) continue;
            TableName tn = TableName.valueOf(name);
            if (!admin.tableExists(tn)) {
                System.err.println("WARN: Table does not exist: " + name);
                continue;
            }
            result.add(tn);
        }
        return result;
    }

    /**
     * Seçili tablolara ait tüm region'ların locality bilgisini toplar.
     */
    private static List<RegionLocalityInfo> collectRegionLocalities(Admin admin,
                                                                    List<TableName> tables) throws IOException {
        if (tables.isEmpty()) {
            return Collections.emptyList();
        }

        ClusterMetrics metrics = admin.getClusterMetrics(
                EnumSet.of(ClusterMetrics.Option.LIVE_SERVERS)
        );
        Map<ServerName, org.apache.hadoop.hbase.ServerMetrics> serverMetricsMap =
                metrics.getLiveServerMetrics();

        List<RegionLocalityInfo> result = new ArrayList<>();

        for (TableName table : tables) {
            for (ServerName server : serverMetricsMap.keySet()) {
                List<RegionMetrics> regionMetricsList = admin.getRegionMetrics(server, table);
                for (RegionMetrics rm : regionMetricsList) {
                    float locality = rm.getDataLocality();
                    String regionNameStr = rm.getNameAsString();
                    byte[] regionNameBytes = rm.getRegionName();

                    RegionLocalityInfo info = new RegionLocalityInfo(
                            table,
                            regionNameStr,
                            regionNameBytes,
                            server,
                            locality
                    );
                    result.add(info);
                }
            }
        }
        return result;
    }

    /**
     * Major compaction tetikler (async).
     */
    private static void triggerMajorCompactionOnRegions(Admin admin,
                                                        List<RegionLocalityInfo> regions)
            throws IOException {
        System.out.println("Triggering major compaction on " + regions.size() + " regions:");
        for (RegionLocalityInfo info : regions) {
            System.out.printf("  majorCompactRegion(%s) for table=%s%n",
                    info.getRegionName(),
                    info.getTableName().getNameAsString());
            admin.majorCompactRegion(info.getRegionNameBytes());
        }
        System.out.println("Major compaction requests sent.");
    }

    /**
     * Major compaction sonrası locality değerlerini tekrar okur,
     * DTO içindeki localityAfter alanını günceller.
     */
    private static void refreshLocalityAfterCompaction(Admin admin,
                                                       List<RegionLocalityInfo> regionsToRefresh)
            throws IOException {

        if (regionsToRefresh.isEmpty()) {
            return;
        }

        Map<TableName, List<RegionLocalityInfo>> byTable = regionsToRefresh.stream()
                .collect(Collectors.groupingBy(RegionLocalityInfo::getTableName));

        ClusterMetrics metrics = admin.getClusterMetrics(
                EnumSet.of(ClusterMetrics.Option.LIVE_SERVERS)
        );
        Map<ServerName, org.apache.hadoop.hbase.ServerMetrics> serverMetricsMap =
                metrics.getLiveServerMetrics();

        Map<String, RegionLocalityInfo> index = new HashMap<>();
        for (RegionLocalityInfo info : regionsToRefresh) {
            String key = compositeKey(info.getTableName(), info.getRegionName());
            index.put(key, info);
        }

        for (Map.Entry<TableName, List<RegionLocalityInfo>> entry : byTable.entrySet()) {
            TableName table = entry.getKey();
            for (ServerName server : serverMetricsMap.keySet()) {
                List<RegionMetrics> rms = admin.getRegionMetrics(server, table);
                for (RegionMetrics rm : rms) {
                    String regionName = rm.getNameAsString();
                    String key = compositeKey(table, regionName);
                    RegionLocalityInfo target = index.get(key);
                    if (target != null) {
                        float newLocality = rm.getDataLocality();
                        target.setLocalityAfter(newLocality);
                    }
                }
            }
        }
    }

    private static boolean isConnectionLoss(Throwable t) {
        while (t != null) {
            if (t instanceof KeeperException.ConnectionLossException) {
                return true;
            }
            t = t.getCause();
        }
        return false;
    }

    private static String compositeKey(TableName table, String regionName) {
        return table.getNameAsString() + "||" + regionName;
    }

    public static class RegionLocalityInfo {
        private final TableName tableName;
        private final String regionName;
        private final byte[] regionNameBytes;
        private final ServerName serverName;
        private final float localityBefore;
        private float localityAfter;

        public RegionLocalityInfo(TableName tableName,
                                  String regionName,
                                  byte[] regionNameBytes,
                                  ServerName serverName,
                                  float localityBefore) {
            this.tableName = tableName;
            this.regionName = regionName;
            this.regionNameBytes = regionNameBytes;
            this.serverName = serverName;
            this.localityBefore = localityBefore;
            this.localityAfter = Float.NaN;
        }

        public TableName getTableName() {
            return tableName;
        }

        public String getRegionName() {
            return regionName;
        }

        public byte[] getRegionNameBytes() {
            return regionNameBytes;
        }

        public ServerName getServerName() {
            return serverName;
        }

        public float getLocalityBefore() {
            return localityBefore;
        }

        public float getLocalityAfter() {
            return localityAfter;
        }

        public void setLocalityAfter(float localityAfter) {
            this.localityAfter = localityAfter;
        }

        @Override
        public String toString() {
            return "RegionLocalityInfo{" +
                    "table=" + tableName.getNameAsString() +
                    ", regionName='" + regionName + '\'' +
                    ", serverName=" + serverName.getServerName() +
                    ", localityBefore=" + localityBefore +
                    ", localityAfter=" + localityAfter +
                    '}';
        }
    }
}