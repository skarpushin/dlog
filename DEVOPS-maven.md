# Deploy to Maven Central

DLog is published to Maven Central (via the Central Portal at https://central.sonatype.com) under
the namespace `com.github.skarpushin`. Only four artifacts are published:

* `com.github.skarpushin:dlog-parent`
* `com.github.skarpushin:dlog-shared`
* `com.github.skarpushin:dlog-client`
* `com.github.skarpushin:dlog-bom`: the Bill of Materials that manages the versions of `dlog-client`
  and `dlog-shared` for client applications (see [README-client.md](README-client.md))

The root `dlog` aggregator, `dlog-webapp`, `dlog-e2e`, `dlog-e2e-logback` and `dlog-resilience` are
excluded from publishing (see the `excludeArtifacts` section of the `release` profile in
`dlog-parent/pom.xml`).

The publishing guide is here: https://central.sonatype.org/publish/publish-portal-maven/

### One-time prerequisites

1. This repository is pushed to GitHub at `https://github.com/skarpushin/dlog`, because the pom
   metadata (`url`, `scm`) references it.
2. The `settings.xml` file defines the server `central`: in the Central Portal, generate a user
   token; the username is the token name and the password is the token value.
3. The `settings.xml` file defines the profile `central` with the `gpg.passphrase` property.
4. The GPG key is in the local key ring, for example after
   `gpg --import maven-release-singing-key.asc`.
5. (**!**) Make sure Java 17 is used.

Example of the `settings.xml` file:

```xml
<settings xmlns="http://maven.apache.org/SETTINGS/1.0.0"
          xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
          xsi:schemaLocation="http://maven.apache.org/SETTINGS/1.0.0
                          https://maven.apache.org/xsd/settings-1.0.0.xsd">
    <servers>
        <server>
            <id>central</id>
            <username>USERNAME</username>
            <password>PASSWORD</password>
        </server>
    </servers>
    <profiles>
        <profile>
            <id>central</id>
            <activation>
                <activeByDefault>true</activeByDefault>
            </activation>
            <properties>
                <gpg.passphrase>GPGPASSPHRASE</gpg.passphrase>
            </properties>
        </profile>
    </profiles>
</settings>
```

### Per-release checklist

1. **Flip the versions**: remove `-SNAPSHOT` from `<version>` in all 9 pom files (the root `pom.xml`,
   `dlog-parent`, `dlog-shared`, `dlog-client`, `dlog-bom`, `dlog-webapp`, `dlog-e2e`,
   `dlog-e2e-logback` and `dlog-resilience`). In `dlog-bom/pom.xml`, also update the managed versions
   of `dlog-shared` and `dlog-client` (they are written as literals). Central refuses SNAPSHOT
   versions. Example: `1.0.0-SNAPSHOT` becomes `1.0.0`.

2. **Dry run: javadoc check** (it catches javadoc errors early):

   ```bash
   mvn clean javadoc:jar -Prelease -pl dlog-parent,dlog-shared,dlog-client
   ```

   The `-pl` list matters: the full-reactor `javadoc:jar` cannot resolve `dlog-webapp`, because that
   module intentionally skips the installation into the local Maven repository (the `skip` option of
   the `maven-install-plugin`). The javadoc of the other modules is validated by the full dry run
   below anyway.

3. **Full dry run**: it performs all the steps of the release process without deploying.

   ```bash
   mvn clean install -Prelease
   ```

   This command compiles all the code, runs all the tests, generates and validates the javadoc,
   creates the source jars, signs the artifacts with GPG and installs them into the local Maven
   repository. When this command completes successfully, you are ready for the actual release.

   (For a local pre-check on a machine without the GPG key, you can add `-Dgpg.skip=true`; the
   signing itself is not validated then.)

4. **Actual release**:

   ```bash
   mvn clean deploy -Prelease
   ```

   The deployments can be viewed here: https://central.sonatype.com/publishing/deployments (with
   `autoPublish=true` and `waitUntil=published`, the build itself waits until the Portal finishes
   the validation and the publishing).

   **Important:** In case of an error, do not resume the Maven build. Start all over again; otherwise
   only a part of your artifacts will be released.

   The publishing plugin performs its final step (bundling, upload and status polling) in the last
   module of the reactor that has the plugin, which is `dlog-resilience`. An error that Maven
   reports on the project `dlog-resilience` (for example a polling timeout) therefore concerns the
   publishing and not that module; check the Portal before you start all over again.

5. **Tag and bump**: tag the release in git (`<version>`, for example `1.11.0`), flip the versions to
   the next `-SNAPSHOT` in all 9 pom files (including the managed versions in `dlog-bom/pom.xml`)
   and push.

### Post-release verification

* https://central.sonatype.com/artifact/com.github.skarpushin/dlog-client shows the artifact; the
  search indexes may take about 30 minutes to populate.
* https://central.sonatype.com/artifact/com.github.skarpushin/dlog-bom shows the BOM.
* From a clean machine, this command resolves the artifact:

  ```bash
  mvn dependency:get -Dartifact=com.github.skarpushin:dlog-client:<version>
  ```
