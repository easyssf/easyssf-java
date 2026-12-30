# Contributing to easyssf

Thanks for your interest. The [README](README.md#build) describes how to build the project and
format the sources; this file describes what happens around a change. [`AGENTS.md`](AGENTS.md)
summarises the layout and conventions of the code for coding agents (and is a fine start for
humans too); the modules with rules of their own have one as well.

## Pull requests

Every pull request refers to a [GitHub issue](https://github.com/easyssf/easyssf/issues) that
describes the problem or the feature, so that the discussion of what to do and why happens before
the code is written and stays findable afterwards. Open the issue first if there is none, and name it
in the description of the pull request (`Closes #123`). The pull requests Dependabot opens are the
exception.

`main` is protected by a [ruleset](.github/rulesets/main.json) (Settings > Rules): every change
arrives through a pull request whose `status` check of the CI is green, force pushes and deletion are
blocked, and the head branch is deleted on merge. No review is required while the project has one
maintainer. Repository admins may bypass the ruleset; releases used that for their version commits
until 0.2.0, since 0.3.0 they go through a pull request too, so the bypass is an emergency exit only. The JSON file in the
repository is the documentation of the ruleset, update it when the rules change (the Rules page can
import it).

Every commit carries a [Developer Certificate of Origin](https://developercertificate.org) sign-off,
the `Signed-off-by: Name <email>` trailer that `git commit -s` adds: it states that you have the right
to submit the change under the project's license. The CI checks it for every commit of a pull request
(merge commits and Dependabot's commits excepted) and tells you how to add missing ones
(`git rebase --signoff`).

## Build artifacts

- **Published POMs are flattened** (`flatten-maven-plugin`, mode `oss`): the POM that goes into a
  jar's artifact has no parent, no imported BOM and every version resolved, so consumers do not see the
  build structure of this repository. The generated `.flattened-pom.xml` files are ignored by git and
  removed by `./mvnw clean`. The parent POM itself is not published.
- **Java modules**: `easyssf-core`, `easyssf-test`, `easyssf-receiver`, `easyssf-receiver-jdbc` and
  `easyssf-transmitter` are explicit modules (`module-info.java`, names `org.easyssf.core`,
  `org.easyssf.test`, `org.easyssf.receiver`, `org.easyssf.receiver.jdbc`, `org.easyssf.transmitter`); Micrometer is `requires static`. The Spring
  Boot modules and the conformance harness are automatic modules, named by the `Automatic-Module-Name`
  manifest entry, which every module sets through the `automatic.module.name` property. A new
  package in an explicit module needs an `exports` line. Surefire runs the tests of the explicit
  modules on the module path; `easyssf-receiver-jdbc` adds `java.naming` for test compilation
  because H2's data source implements a `javax.naming` interface. Surefire keeps JUnit on the class
  path and opens the test packages to it; IntelliJ IDEA puts JUnit on the module path instead, so
  the profile `ide` of the root POM, active only in the IDE (it activates on the `idea.version`
  property the IDE sets), hands surefire an `argLine` that opens every test package of an explicit
  module to `org.junit.platform.commons`, which the IDE copies into its JUnit run configurations.
  The packages are listed in the property `ide.test.add-opens` of each explicit module; a new test
  package there needs a line, or the IDE fails with "does not opens ... to module
  org.junit.platform.commons" while Maven passes.
- **Every module ships an SBOM**, `target/bom.json` in CycloneDX format, attached to the artifact with
  the classifier `cyclonedx`. It lists the compile and runtime dependencies.
- **`.mvn/jvm.config`** silences the schema validator inside the CycloneDX plugin, which warns about
  keywords of the CycloneDX schema it does not know (`meta:enum`, `deprecated`) on every build. The file
  takes JVM arguments only, so this is where its one line is explained.
- **Maven 3.9.x**: the wrapper (`.mvn/wrapper/maven-wrapper.properties`) stays on Maven 3.9 for now.
  Maven 3.10 uses Resolver 2, which writes `_remote.repositories` marker files (and their checksums)
  into the staging directory the `central-publishing-maven-plugin` bundles, and Central rejects the
  bundle with "Bundle has content that does NOT have a .pom file"; the first attempt to release 0.2.0
  failed that way. Dependabot ignores minor and major Maven updates for that reason. Try 3.10 again
  once the plugin (0.11.0 as of 2026-10-04) excludes those files: build the bundle locally with
  `./mvnw -Prelease -Dgpg.skip -DskipTests deploy` against dummy credentials and check
  `target/central-publishing/central-bundle.zip` for `_remote.repositories`. The settings step of the
  workflows that scopes the Central credentials (`repositoryOrigins`, needed by 3.10) stays: Maven 3.9
  only warns about the unknown tag.
- **Database tests**: the JDBC stores are tested on H2 by the normal build and on PostgreSQL,
  MySQL and MariaDB in Testcontainers containers by the tests tagged `database`, which the normal build excludes:
  `./mvnw -pl easyssf-receiver-jdbc -Pdatabase-tests verify` runs them (Docker required). CI runs
  them in the `database` job. The stores also have tables for Oracle Database and Microsoft SQL
  Server, which are tested on a database that somebody started and by no build, as running them
  takes accepting a license: `-Pexternal-database-tests`, with the databases and the system
  properties as the [README of `easyssf-transmitter-jdbc`](easyssf-transmitter-jdbc/README.md#oracle-database-and-sql-server)
  has them, for `easyssf-receiver-jdbc` as well.
- **Redis tests**: the termination of sessions that Spring Session keeps is tested with its JDBC
  store on H2 by the normal build and with its Redis store in a Testcontainers container by the
  tests tagged `redis`, which the normal build excludes:
  `./mvnw -pl easyssf-receiver-spring-boot-autoconfigure -am -Predis-tests verify` runs them (Docker
  required). CI runs them in the `redis` job. Spring Session and Redis are on the test classpath of
  the autoconfigure module for these tests only: `src/test/resources/application.properties`
  excludes their auto-configurations for every other test, and a test that wants one of the stores
  sets `spring.autoconfigure.exclude` itself.
- **Test logging**: `easyssf-receiver/src/test/resources/logback-test.xml` keeps the tests of the plain
  receiver at INFO; the expected failures of the negative tests are logged with their stack traces at
  DEBUG. The Spring Boot modules use Spring Boot's defaults.
- **Mockito** is attached to the test JVM of the autoconfigure module as a Java agent (surefire
  `argLine`, path from the dependency plugin), so it does not attach itself at runtime, which the JDK
  warns about. Tests started from an IDE do not get the agent and show that warning; it is harmless.

## Continuous integration

GitHub Actions, see [`.github/workflows`](.github/workflows):

- [`ci.yml`](.github/workflows/ci.yml) runs for every push to `main` and every pull request, the
  cheap checks first so that a failure costs little:
  1. `changes` classifies the files the change touches; `sign-off` checks the DCO trailers of a pull
     request; `docs` checks the links ([lychee](https://github.com/lycheeverse/lychee),
     [`.lychee.toml`](.lychee.toml)) and the spelling ([typos](https://github.com/crate-ci/typos),
     [`_typos.toml`](_typos.toml)) of the Markdown files when any changed. Both run locally with
     [`etc/check-links.sh`](etc/check-links.sh) and [`etc/check-spelling.sh`](etc/check-spelling.sh),
     for all Markdown files or the ones named.
  2. `build`, only when something but documentation changed: the formatting check, then the
     framework-free modules with their tests on Java 21. Its jars go to the jobs behind as an
     artifact, so they do not build them again.
  3. Behind `build`: `spring` (the Spring Boot modules on Java 21), `jdk` (every module on Java 25,
     and on the newest JDK as a job that does not fail the build; it passes
     `-Dbytebuddy.experimental=true` in case Mockito's Byte Buddy does not know the class file
     version yet), and `database` (the stores of `easyssf-receiver-jdbc` on PostgreSQL, MySQL and MariaDB).
     The `jdk` job is also where a javadoc comment attached to nothing fails the build: the profile
     `dangling-doc-comments` of the root POM turns on javac's lint of that name with `-Werror`
     wherever the build JDK is 23 or newer, which knows the lint; Java 21 does not. To run the check
     locally, build with such a JDK, for example `JAVA_HOME=~/.sdkman/candidates/java/25.0.2-tem
     ./mvnw -o -DskipTests test-compile`.
  4. `status` is green when every job that had to run succeeded; skipped jobs count as green. It is
     the one check to require in the branch protection of `main`, the others come and go with the
     change.
  A pull request from a fork runs with a read-only token and without secrets. Who may trigger a run
  is decided under Settings > Actions > General ("Fork pull request workflows", "Approval for running
  workflows from outside collaborators"). The conformance tests are not part of it.
- [`release.yml`](.github/workflows/release.yml) publishes a release, see below.
- [`conformance.yml`](.github/workflows/conformance.yml) runs the four conformance plans against the
  suite, one job per plan, every night and on demand. The suite and nginx images are the ones
  `ConformanceSettings` of `easyssf-test-conformance` names, the last suite release pinned by digest,
  the single place to change them; a manual run can name other images, for example the registry's
  `latest` tag to try the suite's master ahead of a release.

## Releasing

Releases go to [Maven Central](https://central.sonatype.com) under the namespace `org.easyssf`. The
`release` profile of the root POM builds what Central requires: sources and javadoc jars, GPG
signatures for every file, and `deploy` uploads the whole build as one deployment through the
[`central-publishing-maven-plugin`](https://central.sonatype.org/publish/publish-portal-maven/),
which waits until Central has validated and published it. The parent POM, the examples and the
conformance tests (`maven.deploy.skip`) are built but not published.

The transmitter is in the repository and in no release yet (#55, planned for 0.11.0). Its modules
are in the profile `transmitter` of the root POM, which is active unless `-DskipTransmitter` is
given: every normal build and the `jdk` job of the CI build and test them, and the release
workflow and the snapshots of `main` leave them out, so that a release is built from what it
publishes. `./mvnw -DskipTransmitter install` is that build locally. To release the transmitter,
move its modules back into `<modules>` of the root POM, remove the profile and the
`-DskipTransmitter` of the workflows, and take `maven.deploy.skip` out of the modules that are to
be published.

The workflow needs four repository secrets: `CENTRAL_USERNAME` and `CENTRAL_PASSWORD`, a user token
generated on the portal (account menu, "Generate User Token"), and `GPG_PRIVATE_KEY` and
`GPG_PASSPHRASE`, the ASCII-armored private key of `oss@easyssf.org` and its
passphrase. The public key is on `keys.openpgp.org` and `keyserver.ubuntu.com`.

A release goes through a pull request like every other change to `main`; only the tag is pushed
directly, and tags are not covered by the ruleset. [`etc/release.sh`](etc/release.sh) runs the steps:

1. `etc/release.sh prepare X.Y.Z`, on an up-to-date `main`, creates the branch `release/X.Y.Z` and
   sets the version in every POM and in the dependency snippets of the READMEs, sets
   `project.build.outputTimestamp` to now, and turns the `Unreleased` section of `CHANGELOG.md` into
   the section of `X.Y.Z` with today's date (the workflow publishes that section as the release notes
   and fails without it). Nothing is committed: review the diff, write the lead paragraph of the
   section, and check the dependency snippets of other projects the script lists, such as the Quarkus
   extension's.
2. `etc/release.sh propose [X.Y+1.0]` commits `Release X.Y.Z`, sets the next development version
   (the next minor by default) and commits `Start X.Y+1.0`, pushes the branch and opens the pull
   request with the release notes in its description. The release pull request is, like Dependabot's,
   the exception to the rule that a pull request refers to an issue. **Merge it with a merge commit or
   a rebase, not a squash**: the commit `Release X.Y.Z` has to reach `main` as it is, because the tag
   goes on it. With `--dry-run` the step stops after the two commits; running it again pushes and
   opens the pull request, and it does the same after a push or `gh` call that failed. The two
   commits travel in one pull request so that `main` is at a snapshot version before and after the
   merge, with the released version on exactly one commit in between.
3. `etc/release.sh release`, on `main` after the merge, finds the commit `Release X.Y.Z`, checks its
   POM version and changelog section, creates the signed tag `vX.Y.Z` on it and pushes the tag, then
   watches the release workflow, which checks that the tag matches the POM version, runs the tests,
   signs, publishes, and creates the GitHub release with the changelog section and the SBOMs
   attached. The artifacts are on Central a few minutes after the workflow finishes; search indexes
   them within hours. If the pull request was squashed, the script says so: `main` then has no commit
   with the release version, and the two commits have to be brought back with a new pull request.

The script refuses to run on the wrong branch, on a `main` that differs from `origin/main`, on a dirty
tree, or for a tag that exists. Between the merge and the next snapshot commit, `main` carries the
release version for one commit, which the snapshot publishing job recognizes and skips. The admin
bypass of the ruleset is not needed for releases.

Snapshots of `main` are published by `ci.yml` to the
[Central snapshot repository](https://central.sonatype.com/repository/maven-snapshots/) while the
repository variable `PUBLISH_SNAPSHOTS` is `true`. Consumers add that repository with
`<snapshots><enabled>true</enabled></snapshots>`.

Both workflows let `setup-java` write the `settings.xml` with the Central token as the server
`central`, and then add `<repositoryOrigins>https://central.sonatype.com</repositoryOrigins>` to that
server. Maven 3.10 offers the credentials of a settings server only to repositories whose origin it
can associate with the server id, and `central` is also the id of Maven Central, so without the
origin the uploads to `central.sonatype.com` get no credentials and fail with `401`. (The alternative,
`-Dmaven.repository.credentialScope=id`, restores the id-only matching of Maven 3.9 for every
server.)

To try the release build locally without signing or uploading:
`./mvnw -Prelease -Dgpg.skip verify`. With the key in the local keyring, set `MAVEN_GPG_PASSPHRASE`
to sign as well; the passphrase never goes on the command line.
