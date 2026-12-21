# Change Log :: RDF ABAC

## 4.2.8 (unreleased)
- Memory fix: the RocksDB dictionary label store's label cache now holds one `Label` per distinct label instead of a copy
  per cached quad. Stores usually have a handful of distinct labels but cache up to a million quads, so this saves about
  95 bytes per cached quad in the measured workload (more for longer labels), roughly 95 MB of heap per labelled dataset
  when the cache is full. `Label` now defensively copies constructor input and returned byte arrays so shared instances
  cannot be changed by callers.
- The label cache size can now be configured at store creation with the JVM property
  `abac.labels.rocksdb.labelCacheSize` (default `1000000`). Measurements with short URI terms gave roughly 200-400 bytes
  per cached quad depending on node sharing, or roughly 200-400 MB per labelled dataset at the default. These are examples,
  not upper bounds: long literal keys can push a full cache beyond 1 GiB even with shared labels. Size the cache using
  representative data and lower it on small heaps; values below 1 or not integers use the default.
- `Label.fromText(text, charset)` now encodes the text with the given charset; it previously used the platform default.
  The RocksDB dictionary label store normalizes labels to UTF-8 before caching and writing, so non-UTF-8 input keeps the
  same text after cache eviction or reopening the store.

## 4.2.7
  - Data security plugin improvements:
      - `RdfAbacDatasetGraphLabelled` now implements `defaultLabel()`, returning the dataset's default label (empty if none is set)

## 4.2.6
- Performance fix: the RocksDB dictionary label store no longer empties its whole label cache (up to a million labels)
  when a transaction that bulk-wrote labels commits, or when any write transaction aborts. It now invalidates only the
  labels the transaction changed. Under query load the cache is full, so every ingest commit used to cost CPU to clear
  it, GC to reclaim it, and cold label lookups afterwards. A transaction that writes more than 100,000 distinct quads still
  invalidates the whole cache. Configure this limit at store creation with the JVM property `abac.labels.rocksdb.maxTrackedQuadsPerTransaction` (zero or negative means full invalidation for any write). 
  New metrics `labelCacheFullInvalidations` and `labelCacheQuadInvalidations` have been added.

## 4.2.5
- Performance fix: huge wins for SPARQL queries across named graphs (distributions) via applying ABAC in index scans.  

## 4.2.4
- Performance fix: the RocksDB dictionary label store no longer uses Smart Cache Storage's bloom filter. Once a store
  held a few million labels, typically after compaction, each file's filter block outgrew its block cache shard and was
  re-read from disk on every lookup, slowing label lookups and every ABAC-checked query 20-40 times. Existing stores
  benefit when next opened, with no rebuild. Setting the system property `abac.labels.rocksdb.bloomFilter=true`
  restores the filter.

## 4.2.3
- Build improvements - Apache Jena v6.3.0

## 4.2.2 
- Performance improvement - change in per-request eval cache allocation 

## 4.2.1

- Publish `telicent-data-security-rdf-abac-plugin` to Amazon ECR via the shared container publishing action,
  authenticated with GitHub OIDC. The scratch-based Image Volume contains the plugin,
  registration and runtime JARs, excluding application-supplied Core, logging, servlet, Jena and Kafka libraries.
- Gate image publishing on filesystem validation and a smoke test with an isolated Smart Caches Core host classpath.
  Image versions now follow RDF-ABAC releases; application and chart adoption remain separate tasks.

## 4.2.0
- The RDF ABAC implementation of the Telicent Smart Caches Data Security Plugin has moved here from Smart Caches Core
  (1.9.0 and earlier) as new modules `data-security-plugin-rdf-abac` and `data-security-plugin-rdf-abac-registration`.
  Their Maven coordinates (`io.telicent.smart-caches`) are unchanged but they are now versioned and released with this
  project, so dependants must update the version they use for these artifacts to the version of this project.
    - The plugin's `jena-fuseki-main` dependency now picks up this project's managed exclusion of
      `commons-fileupload2-jakarta-servlet6` (CVE-2025-48976), so that, and with it `commons-fileupload2-core` and
      `commons-io`, no longer come transitively through the plugin.  Applications that need them must declare them.
- Fixed a race in the RocksDB dictionary label store where a label lookup still loading when a bulk write relabelling
  the same quad committed could leave the old label cached, so later lookups returned it until the next cache clear.
- Build improvements:
    - Smart Cache Storage upgraded to 0.15.2
    - Jetty upgraded to 12.1.14

## 4.1.2
- Further performance improvements.

## 4.1.1
- Adding performance improvements - improve de-duplication, batching and additional metrics.

## 4.1.0

- Return `DatasetGraphFilteredUnionView` rather than the base Jena `DatasetGraphFilteredView` when applying dataset
  filter.  This addresses some bugs identified where union default graph mode did not work consistently for some code
  paths which could lead to data that should have been visible being filtered out.
- Build improvements:
    - SLF4J upgraded to 2.0.20
    - Smart Cache Storage upgraded to 0.15.0
    - Various build and test dependencies upgraded to latest available

## 4.0.0

This is a major release which deprecates the legacy RocksDB label store and related legacy formats in favour of the
newer dictionary store that was introduced in the 3.x release line.  Automatic migration from legacy format stores
remains fully tested and supported.

- **BREAKING**: RocksDB assemblers always create `DictionaryLabelStoreRocksDB` with hash-based keys
  (XX128 by default; `labelsStoreByHashFunction` remains configurable).
- `LegacyLabelsStoreRocksDB` is no longer in the production artifact; it remains in test sources for migration tests.
- Removed `Labels.compactLabelsStoreRocksDB`; consumers must use `CompactCapable` and `BackupRestoreCapable`.
- `labelsStoreLegacy`, `labelsStoreByString`, `labelsStoreByHash` and `labelsStoreByteBufferSize` are ignored with
  warnings.
- Opening a legacy database automatically migrates it permanently. Back up databases before upgrading; rollback requires
  restoring a pre-upgrade backup. Coordinate this release with Smart Caches Core and SC-Graph capability API updates.
- Build improvements:
    - Registered the general RocksDB store test battery against the default XX128 dictionary store.
    - BouncyCastle upgraded to 1.86
    - Guava upgraded to 33.7.1-jre
    - SLF4J upgraded to 2.0.19
    - Smart Cache Storage upgraded to 0.14.1
    - Various build and test dependencies upgraded to latest available

## 3.1.6

- Build improvements:
    - Smart Cache Storage upgraded to 0.14.0
    - Various build and test dependencies upgraded to latest available

## 3.1.5

- Build improvements:
    - Apache Jena upgraded to 6.2.0
    - BouncyCastle upgraded to 1.85
    - Log4j2 upgraded to 2.26.1
    - Smart Cache Storage upgraded to 0.13.1
    - Reduced release size to Maven Central by not publish modules that are irrelevant outside local development on this
      repository and only publishing JSON format SBOMs
    - Various build and test dependencies upgraded to latest available

## 3.1.4
- RocksDB improvements:
  - Improved configuration
  - Additional metrics

## 3.1.3
- RocksDB improvements:
    - Implemented remove functionality
    - Performance improvements

## 3.1.2

- Added customisable Dataset Filter Provider extension point
- RocksDB improvements:
  - Improved logging surrounding restore operation
- Build improvements:
    - Changed Maven Central plugin to `waitUntil` the `validated` state rather than the `published` state as otherwise
      builds would sometimes time out due to Maven Central load/outages as publishing is much slower than just
      validation
    - Fixed Maven CycloneDX plugin to always generate SBOMs even when Maven Central plugin is skipping normal
      deployment in favour of its own deployment approach

## 3.1.1

- RocksDB improvements:
    - Improved automatic migration from legacy to modern store format.  Previously any corrupt keys/values caused the
      entire migration to fail which could place applications into a crash-restart loop if they need to open the labels
      store before beginning work.  Automated migration now deals more gracefully with some label store corruption, if
      corruption is above a certain percentage then migration will still fail as heavily corrupted stores indicate more
      serious problems whereas a few corrupted entries can be discarded.
- Enables an optional union default graph mode for querying ABAC datasets held in named graphs. This mode allows queries
  to be written using graph triple patterns which would normally only match the default graph, but will instead match
  against all named graphs. To enable this mode the environment variable `ROUTE_TO_NAMED_GRAPHS` must be set to `true`.
- Build improvements:
    - Apache Jena upgraded to 6.1.0
    - Upgraded BouncyCastle to 1.84
    - Upgraded Log4j to 2.26.0
    - Upgraded Smart Cache Storage to 0.11.2

## 3.1.0

- RocksDB improvements:
    - Added backup/restore and compaction support to `DictionaryLabelsStoreRocksDB`
- Build improvements:
    - Apache Commons Codec upgraded to 2.21.0
    - Apache Commons IO upgraded to 2.22.0
    - Smart Cache Storage upgraded to 0.11.1

## 3.0.0

This is a major version with signficant **BREAKING CHANGES** that will require consumers to adapt their existing code
for:

- Refactored `LabelsStore` interface, notably:
    - All methods that returned or took a `List<Label>` now return/take a singular `Label`
    - Added new `add()` and `remove()` overloads that allow for associating labels with `Quad`'s not just `Triple`'s
    - All existing implementations now treat `Triple` as a `Quad` with `Quad.defaultGraphIRI` as the graph
    - All methods that only take a `Triple` marked as deprecated
    - `forEach()` signature changed to take a `Consumer<Quad, Label>`
- Refactored RocksDB backed label stores
    - Existing `LabelsStoreRocksDB` renamed to `LegacyLabelsStoreRocksDB` and moved to package
      `io.telicent.jena.abac.labels.store.rocksdb.legacy`
        - Existing implementation modified to conform to updated `LabelsStore` interface
        - Note that some functionality of the new interface (labelling quads outside the default graph) is intentionally
          **NOT** implemented as that isn't possible without breaking backwards compatibility with existing on disk
          stores.
    - Added new `DictionaryLabelsStoreRocksDB` in package `io.telicent.jena.abac.labels.store.rocksdb.modern`
        - This replaces the existing legacy store, and includes support for [automatically
          migrating](#migrating-legacy-rocksdb-stores) legacy stores.
        - Only `StoreFmtByHash` is permitted as the `StoreFmt` for this new store as the other pre-existing store
          formats are considered deprecated as they are inefficient and aren't compatible with labelling quads
        - This is built upon our [Smart Cache Storage](https://github.com/telicent-oss/smart-cache-storage) libraries
          `LabelsStore` API and wraps it into the RDF-ABAC `LabelsStore` API
    - `StoreFmt` interface refactored to reflect ability to label quads
        - Added `formatLabel()` and `formatQuad()` to `StoreFmt.Encoder` interface
        - Added `parseQuad()` and `parseLabel()` to `StoreFmt.Parser` interface
        - `StoreFmtByNodeId` marked as deprecated, and for removal, no persistent node table was ever implemented so
          this was **NEVER** suitable for production usage
        - `StoreFmtByString` marked as deprecated since it offers very inefficient storage utilisation
        - Added explicit store format tracking into the on-disk database so we can detect format mismatches at startup
          and refuse to run. Otherwise mismatched store formats could lead to labels not being properly retrieved and
          applied.
        - `Hasher` implementations have better `toString()` implementations to ensure they all return a unique name.
          Previously their names were based on the hash function implementation, for some hash functions which offer
          multiple hash lengths the implementation class was the same. Thus the hashers could not be uniquely
          identified and the above store format check would incorrectly pass.
- `ABAC.filterDataset()` now returns a `DatasetGraphFilteredView` that provides access to all named graphs in the
  underlying `DatasetGraph` to which ABAC filtering is being applied. Previously the resulting view would only provide
  access to triples in the default graph.
- Removed all remaining vestiges of deprecated pattern matching for labels
    - **NB** Pattern based wildcard labelling was already disabled for a long time
    - Removed `LabelsStoreMemPattern`
    - Removed pattern based logic from other `LabelsStore` implementation
    - i.e. a `Quad`/`Triple` **MUST** be labelled precisely, and is otherwise considered not labelled
- Labels Graph changes:
    - The RDF serialization of a labels graph has been updated as follows:
        - A pattern, the object of an `authz:pattern` triple **MAY** now have an optional 4th token to indicate the
          named graph for the quad that the pattern applies to e.g. `[] authz:pattern 'ex:graph ex:subject ex:predicate
          ex:object'`. Existing labels graphs which have patterns containing only three tokens are treated as declaring
          labels for quads in the default graph.
        - Each pattern **MUST** have one, and only one, `authz:label` triple associated with it. It is no longer
          permitted to have multiple `authz:label` triples associated with a single pattern. If existing label graphs
          have this then those labels should be appropriately combined, e.g., `[] authz:label "employee" ; authz:label
          "admin"` should become `[] authz:label "employee && admin"`
        - The object of an `authz:label` triple may now be an `xsd:base64Binary` literal if a graph needs to encode a
          label that cannot be safely persisted directly in the RDF syntax being used.
        - The value of an `authz:label` is no longer required to be a valid RDF-ABAC label. This permits a label graph
          to encode labels in other labelling schemes.

### 3.x Migration Guide

#### General API Usage

The main changes, as noted above, are in method signatures around assigning and retrieving labels. Where you previously
would pass in/get returned multiple labels i.e. `List<Label>` you will now pass in/get returned a singular `Label`. The
other main signature change is that where you would previously have called `labelsForTriple(Triple)` to retrieve labels
for a given `Triple` you should now be calling `labelForQuad(Quad)` instead.

#### Label Graph Usage

If you are using RDF label graphs to declare fine-grained labels for data then you **MAY** need to make some changes.
Firstly if you have any graphs where you declare multiple `authz:label` triples for a single pattern e.g.

```
[] authz:pattern 'ex:subject ex:predicate ex:object' ;
   authz:label "employee" ; 
   authz:label "admin" .
```

Then you will need to combine the multiple labels into a single label e.g.

```
[] authz:pattern 'ex:subject ex:predicate ex:object' ;
   authz:label "employee && admin" .
```

Secondly if you wish to start labelling quads instead of triples your `authz:pattern` values **MUST** be updated to
insert the graph name as the first token of the pattern e.g.

```
[] authz:pattern 'ex:graph ex:subject ex:predicate ex:object' ;
   authz:label "employee && admin" .
```

#### RocksDB Storage Usage

If you were creating a `LabelsStoreRocksDB` directly then you will need to change the class and package to
`LegacyLabelsStoreRocksDB`. If you were creating this storage indirectly, e.g., via an RDF configuration file, then
existing configuration continues to work as-is for the time being.

If you continue to use the legacy store then some functionality will produce errors e.g. trying to add/retrieve a label
for a `Quad` outside of the default graph as the legacy on-disk store formats are not able to store quad to label
mappings.

##### Using the new RocksDB store

For users of RDF configuration files you can set the new `authz:labelStoreLegacy` property to
`false` if you wish to enable usage of the new store e.g.

```ttl
<#datasetAuth> rdf:type authz:DatasetAuthz ;
    authz:labelsStore [
      authz:labelsStorePath "/path/to/label-store/" ;
      # Disable the legacy mode store in favour of the modern store
      authz:labelsStoreLegacy false ;
      # Configure the desired hash function for the modern store
      authz:labelsStoreByHash true ;
      authz:labelsStoreByHashFunction "xx128"
    ] ;
    authz:dataset :basedata ;
    authz:authServer true 
    .
```

In future releases we will change the default to automatically create the new store rather than the legacy store but in
the interests of allowing users time to migrate we have not done that in the `3.0.0` release.

##### Migrating legacy RocksDB stores

**IMPORTANT** This migration is a one way one time process after which the legacy column families will be dropped, you
**MUST** take a backup of your existing legacy store before proceeding with this procedure if you want to be able to
revert the migration.

Firstly you need to determine what `StoreFmt` you are currently using as to whether migration is supported:

| Legacy `StoreFmt`  | Migration Supported                          |
|--------------------|----------------------------------------------|
| `StoreFmtByString` | Yes                                          |
| `StoreFmtByHash`   | Yes, configured hash function **MUST** match |
| `StoreFmtByNodeId` | No, format never properly supported          |

In order to migrate simply open the RocksDB database with the new `DictionaryLabelsStoreRocksDB` implementation, and if
using `StoreFmtByHash` ensuring the hash function matches that used for the legacy database. This will automatically
detect the pre-existing legacy format data and begin migration. This migration is atomic, transactional and safe
against interruptions, i.e. if your process is terminated during migration then the migration will resume where it left
off upon next store open. Progress is reported to logs during migration including a percentage indicator.

For uses of RDF configuration files you can set the new `authz:labelsStoreLegacy` property to `false` to instruct the
assembler layer to open your database using the new store implementation.

As already noted once migration has started you will not be able to open your database with the
`LegacyLabelsStoreRocksDB` anymore. Therefore ensure you take a backup of your existing database prior to starting the
migration.

#### Querying Named Graphs

Prior to 3.0.0 when using the RDF-ABAC integration with Fuseki your SPARQL queries were only able to access data in the
default graph. From 3.0.0 onwards this restriction is removed and your queries can now access any named graphs in the
underlying dataset provided that:

1. You use `GRAPH` clauses in your queries e.g. `SELECT * WHERE { GRAPH <https://example.org/graph> { ?s ?p ?o }}`.
2. The quads in those named graphs are appropriately labelled such that your user is permitted to see them.

> Note that using `FROM` or `FROM NAMED` clauses in queries is **NOT** permitted and will result in a 400 Bad Request
> response.

It is possible to use union default graph by explicitly naming it in your queries i.e. `SELECT * WHERE { GRAPH
<urn:x-arq:UnionGraph> { ?s a ?type }}`.

> Note that currently ABAC datasets are **NOT** compatible with the automatic TDB union default graph mode supported by
> Fuseki configuration even if the dataset underlying your ABAC dataset is TDB.

Both of these limitations **MAY** be addressed in future releases but users should be aware of them for the time being.

## 2.0.3

- Build improvements:
    - Rotated Maven signing key

## 2.0.2

- RDF-ABAC label syntax now permits numbers to be used as attribute names
- Build improvements:
    - RocksDB upgraded to 10.5.1
    - Various build and test dependencies upgraded to latest available

## 2.0.1

- Build improvements:
    - Upgrading Jetty (CVE-2026-1605)

## 2.0.0

- Build improvements:
    - **BREAKING** Minimum Java version is now 21
    - Apache Commons FileUpload upgraded to 2.0.0-M5
    - Apache Jena upgraded to 6.0.0
    - Log4j2 upgraded to 2.25.3
    - Various build and test dependencies upgraded to latest available

## 1.1.4

- Added OS level to `clearance` and `classification` attribute hierarchies

## 1.1.3

- Added hardcoded fallback for `clearance` attribute hierarchy
- Build improvements:
    - Apache Commons Lang upgraded to 3.20.0
    - Various build and test dependencies upgraded to latest available

## 1.1.2

- Fixes for Auth Server integration.
- Fixes for loading data labels for testing.

## 1.1.1

- Fixed a bug when loading a `DatasetAuthz` dataset from an RDF configuration file that used the new `authz:authServer`
  property introduced in 1.1.0
- Added hardcoded fallback for `classification` attribute hierarchy
- Build improvements:
    - Upgraded Apache Jena to 5.6.0
    - Upgraded various build and test dependencies to latest available

## 1.1.0

- Added support for obtaining user attributes from an OAuth2/OIDC compliant servers `/userinfo` (or equivalent) endpoint
  as `AttributesStoreAuthServer`
    - Added new `UserInfoEnrichmentFilter` for augmenting incoming requests with retrieved user info
- Made operation constants in `ServerABAC.Vocab` public
- Build improvements:
    - Upgraded Apache Commons FileUpload to 2.0.0-M4
    - Upgraded Apache Jena to 5.5.0
    - Upgraded Guava to 33.5.0-jre
    - Upgraded Log4j to 2.25.2
    - Upgraded various build and test dependencies to latest available

## 1.0.2

- Build improvements:
    - Upgraded RocksDB to v10.2.1

## 1.0.1

- Reverted `SysAbac.hSecurityLabel` constant type to a `String`
- Build improvements:
    - Upgraded Apache Commons BeanUtils to 1.11.0
    - Upgraded various build and test dependencies to latest availableq

## 1.0.0

- **BREAKING** Changed security labels from being a plain `String` to being an immutable `Label` class wrapping a byte
  array and `Charset`.
- Build improvements:
    - Upgraded Apache Jena to 5.4.0
    - Upgraded SLF4J to 2.0.17
    - Added some performance benchmarks to better asses proposed improvements
    - Upgraded various build and test dependencies to latest available

## 0.73.4

- Fixed bug introduced in (0.73.3) for default label processing.

## 0.73.3

- Further improvements to Blank Node processing.

## 0.73.2

- Correcting issue with Blank Node processing.

## 0.73.1

- Refactored restore operation.

## 0.73.0

- Reinstated 2 argument constructor for `AttributesStoreRemote` that was unintentional breaking change in previous
  release
- Upgraded Log4j to 2.24.2
- Upgraded various build and test dependencies to latest available

## 0.72.1

- Adding backup/restore RocksDB functionality.

## 0.72.0

- Upgraded Apache Jena to 5.2.0
- Removed some no longer needed exclusions

## 0.71.10

- Upgrade Protobuf to 4.28.2
- Upgraded various dependencies to latest available
- Refactor POM to be consistent with other Telicent repositories
- Improved documentation for new users

## 0.71.9

- Upgrade Protobuf to 4.27.5

## 0.71.8

- **Experimental:** Added support for using a hash function to encode keys for RocksDB Labels Store

## 0.71.7

- Further increased byte buffer size when encoidng keys for RocksDB Labels Store

## 0.71.6

- Bug fix for an upstream Jena issue around maximum lock count exceeded

## 0.71.5

- Increased byte buffer size used when encoding keys for RocksDB Labels Store

## 0.71.4

- Add dependency exclusions to fix a JUnit dependency that was unintentionally
  leaked into compile scope by one of our dependencies
- Fixes a packaging error that prevented publishing to Maven Central, therefore
  this release includes the following content intended for a prior release:

### 0.71.3

- Removed never implemented expression language features from documentation
- Build improvements:
    - Apache Jena upgraded to 5.1.0
    - Log4J upgraded to 2.23.1
    - RocksDB upgraded to 9.4.0
    - SLF4J upgraded to 2.0.13
    - Various build and test dependencies upgrade to latest available

## 0.71.2

- First release to Maven Central

## 0.71.1

- Bug fix around transaction promotions when used ABAC is configured with a RocksDB Label Store

## 0.71.0

- Assorted bug fixes and dependency updates

## 0.70.0

- Prepare for open source.

## 0.60.0

- Improve in-memory LabelsStore, now called LabelsStoreMem
- Same policy for bad labels and duplicates labels across in-memory and
  persistent labels stores. Labels are checked before being stored.
- Remove support for labels persistence in a triple store.

## 0.50.1

- Bug fix

## 0.50.0

- RocksDB back LabelsStore.

## 0.20.0

- Change to "replace" policy for a duplicate label for a triple
- Include RocksDB label store code (not active)
