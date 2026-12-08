## Deploy to Maven Central

DLog is published to Maven Central (via the Central Portal at https://central.sonatype.com) under the
namespace `com.github.skarpushin`. Only four artifacts are published:

* `com.github.skarpushin:dlog-parent`
* `com.github.skarpushin:dlog-shared`
* `com.github.skarpushin:dlog-client`
* `com.github.skarpushin:dlog-bom` - Bill of Materials that manages versions of `dlog-client` and
  `dlog-shared` for client applications (see README-client.md, **Client Java Spring Applications**)

`dlog-webapp`, `dlog-e2e`, `dlog-resilience` and the root `dlog` aggregator are excluded from
publishing (see the `excludeArtifacts` section of the `release` profile in `dlog-parent/pom.xml`).

Guide: https://central.sonatype.org/publish/publish-portal-maven/

### One-time prerequisites

 1. This repository is pushed to GitHub at `https://github.com/skarpushin/dlog` - the pom metadata
    (`url`, `scm`) references it.
 1. `settings.xml`: server "central" defined (Central Portal -> *Generate User Token*; username =
    token name, password = token value)
 1. `settings.xml`: profile "central" defined with "gpg.passphrase" property settings
 1. gpg key is in local key ring. i.e.: `gpg --import maven-release-singing-key.asc`
 1. (**!**) Make sure Java 17 is used

settings.xml example:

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

1. **Flip versions**: remove `-SNAPSHOT` from `<version>` in all 8 pom files (root `pom.xml`,
   `dlog-parent`, `dlog-shared`, `dlog-client`, `dlog-bom`, `dlog-webapp`, `dlog-e2e`,
   `dlog-resilience`). In `dlog-bom/pom.xml` also update the managed versions of `dlog-shared` and
   `dlog-client` (written as literals). Central refuses SNAPSHOT versions. Example:
   `1.0.0-SNAPSHOT` -> `1.0.0`.

2. **Dry run - javadoc check** (catches javadoc errors early):
   `mvn clean javadoc:jar -Prelease -pl dlog-parent,dlog-shared,dlog-client`

   The `-pl` list matters: the full-reactor `javadoc:jar` cannot resolve `dlog-webapp` because that
   module intentionally skips local-repo installation (`maven-install-plugin` skip). Javadoc of the
   other modules is validated by the full dry run below anyway.

3. **Full dry run** - performs all steps of the release process without deploying:
   `mvn clean install -Prelease`

   This will:
   - Compile all code
   - Run all tests
   - Generate and validate javadocs
   - Create source jars
   - Sign the artifacts with GPG
   - Install to your local Maven repository

   If this command completes successfully, you're ready for the actual release.

   (For a local pre-check on a machine without the GPG key you can add `-Dgpg.skip=true`, but
   signing itself is only validated without it.)

4. **Actual release**: `mvn clean deploy -Prelease`

   Deployments can be viewed here: https://central.sonatype.com/publishing/deployments
   (with `autoPublish=true` + `waitUntil=published` the build itself waits until the Portal
   finishes validation and publishing).

   **!!! IMPORTANT !!!** In case of an error DO NOT resume maven build. Start all over again,
   otherwise only part of your artifacts will be released.

5. **Tag and bump**: tag git (`dlog-<version>`, e.g. `dlog-1.0.0`), flip versions to the next
   `-SNAPSHOT` in all 8 pom files (including the managed versions in `dlog-bom/pom.xml`), push.

### Post-release verification

* https://central.sonatype.com/artifact/com.github.skarpushin/dlog-client shows the artifact
  (search indexes may take ~30 minutes to populate)
* https://central.sonatype.com/artifact/com.github.skarpushin/dlog-bom shows the BOM
* From a clean machine: `mvn dependency:get -Dartifact=com.github.skarpushin:dlog-client:<version>`
  resolves

### Web UI docker image

Publishing the DLog WebUI docker image to Docker Hub (`skarpushin/dlog`) is a separate and
independent release process, documented in `DEVOPS-DOCKERHUB.md` in the repo root (automated
by `run-dlog-locally/release-to-dockerhub.sh`). It is deliberately not part of the checklist
above: a Maven Central release may include only client-side changes that do not affect the
Web UI, and the docker image may be released without publishing any Maven artifact.
