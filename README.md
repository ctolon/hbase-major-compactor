# HBase Major Compactor

## Summary
This Project contains Hbase major compaction pipeline for low locality regions on user tables

Pipeline:
1. Connect to HBase cluster and retrieve region metrics for selected tables
2. Identify regions with data locality below the specified threshold
3. Trigger major compaction on low-locality regions to improve data locality

## Requirements

- Java 8 or higher
- HBase 2.4.17 client libraries
- Access to HBase cluster with ZooKeeper
- Maven 3.x for building

## Building

Download related HBase JARs with jar-downloader.sh (based on HBase version):

```shell
bash jar-downloader.sh
```

Build project with Maven:

```shell
bash build-jar.sh
```

This will create `target/compactor-1.0-SNAPSHOT.jar` and copy all dependencies to `target/lib/`.

## Usage

Basic syntax:

```shell
java -jar target/compactor-1.0-SNAPSHOT.jar [options]
```

### Options

- `--tables=*` - Process all non-system tables (default)
- `--tables=ns1:tbl1,ns1:tbl2` - Comma-separated list of specific tables
- `--threshold=<float>` - Locality threshold (0.0 - 1.0), default is 1.0
- `--mode=analyze` - Only analyze locality without compaction
- `--mode=compact` - Analyze and trigger major compaction on low-locality regions

### Examples

Analyze all tables with threshold 1.0:

```shell
java -jar target/compactor-1.0-SNAPSHOT.jar --tables=* --threshold=1.0 --mode=analyze
```

Trigger compaction on specific table with 95% threshold:

```shell
java -jar target/compactor-1.0-SNAPSHOT.jar --tables=mydb:users --threshold=0.95 --mode=compact
```

## Configuration

The tool reads HBase configuration from the environment. You can override retry and timeout settings by modifying the Configuration object in the source code:

- `zookeeper.recovery.retry` - Number of retry attempts for ZooKeeper connection (default: 3)
- `hbase.client.retries.number` - Number of retry attempts for HBase operations (default: 3)

## Output

The tool displays:
- Selected tables
- Region metrics with locality values
- List of regions below the threshold
- Compaction trigger confirmations (in compact mode)

## Error Handling

If the tool cannot connect to HBase after maximum retries, it will:
1. Display error message with connection details
2. Exit with status code 2

Check that HBase and ZooKeeper are running and accessible before running the tool.
