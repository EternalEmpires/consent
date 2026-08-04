# Consent

Consent tracks whether players have agreed to [Eternal Empires](https://eternalempires.net)'s terms and conditions, and prompts them again whenever the terms change. Players confirm through Minecraft's dialog UI rather than a chat message, so acceptance is a deliberate, unambiguous action.

## What it does

The current terms document has a version. Each player's acceptance is tracked against that version as a `ConsentAcceptanceState`: `ACCEPTED` (agreed to the current version), `ACCEPTED_OUTDATED` (agreed to an older version — the terms have changed since and need re-acceptance), or `UNKNOWN` (no record at all, typically a new player). A `PlayerDialogListener` shows the consent dialog when a player's state isn't `ACCEPTED`, and an admin can bump the terms version with `/consent update`, which immediately puts every previously-accepted player into `ACCEPTED_OUTDATED` until they re-confirm.

The Velocity module tracks the same acceptance state at the proxy level, so a player can be gated before they even reach a backend server.

### Commands

| Command | Description | Permission |
|---|---|---|
| `/consent update` | Bump the terms version, requiring everyone to re-accept | `consent.command.consent.update` |

## The API

`ConsentVersionProvider` reads and updates the current terms version. `ConsentAcceptanceProvider` resolves a player's `ConsentAcceptanceState` against it. Fetching or updating the version can throw `ConsentVersionRequestException` if the underlying request fails.

## Modules

- **`api`** — the public interfaces (`ConsentVersionProvider`, `ConsentAcceptanceProvider`, `ConsentAcceptanceState`, `ConsentVersionRequestException`). No implementation, published for other plugins to depend on.
- **`common`** — the MongoDB-backed implementation via Morphia.
- **`paper`** — the Paper plugin: the dialog prompt and `/consent update` command.
- **`velocity`** — the Velocity platform module, enforcing consent at the proxy.

## Requirements

Java 21, a MongoDB instance, [multilanguage](https://github.com/eternalempires/multilanguage), and either Paper 1.21+ or Velocity depending on which module you run.

## Building

```bash
./gradlew build
```

To get a plugin jar, build the platform module's shadow jar, e.g.:

```bash
./gradlew paper:shadowJar
```

The resulting jar is written to `paper/build/libs/` (or `velocity/build/libs/`).

## Configuration

On first run, `database.yml` is generated, configuring the MongoDB connection used to store terms versions and player acceptance records.

## Using the API from another plugin

If your plugin needs to gate a feature behind current-terms acceptance, depend on `consent-api`:

```groovy
repositories {
    maven {
        url 'https://packages.eternalempires.net'
    }
}

dependencies {
    compileOnly 'net.eternalempires:consent-api:VERSION'
}
```

Replace `VERSION` with the release you want to target — see the [Releases](https://github.com/eternalempires/consent/releases) page for available versions.

## License

See [LICENSE](LICENSE).

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).
