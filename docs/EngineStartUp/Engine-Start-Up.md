## Engine Start-Up

```mermaid
graph TD;
    PreInitialise[Pre-Initialise]
    subgraph InitialiseManagers[Initialise Managers]
        ModuleManager --> ModuleTypeRegistry --> ReflectFactory --> CopyStrategyLibrary --> TypeHandlerLibrary
        TypeHandlerLibrary --> ModuleAwareAssetTypeHandler --> AssetManager
    end
    subgraph Initialise
        ConfigurationSubsystem --> TimeSubsystem --> OtherSubsystems[Other Subsystems...] --> MonitoringSubsystem
        MonitoringSubsystem --> PhysicsSubsystem --> CommandSubsystem --> NetworkSubsystem
        NetworkSubsystem --> WorldGenerationSubsystem --> GameSubsystem --> I18nSubsystem --> TelemetrySubsystem
    end
    InitialiseAssets[Initialise Assets]
    PostInitialise[Post-Initialise]

    PreInitialise --> ModuleManager
    AssetManager --> ConfigurationSubsystem
    TelemetrySubsystem --> InitialiseAssets --> PostInitialise
```

### Why three phases?
_These are just my guesses based on the provided documentation._
#### Pre-initialise
This phase allows for doing most of the initialisation for a subsystem that does not rely on other subsystems.
Any subsystem state that needs to be accessed from other subsystems should be initialised here.

#### Initialise
This is the first point at which subsystems have access to the module context. Most subsystems will properly initialise
themselves here. It also allows subsystems to interact in a limited fashion, although this shouldn't be often needed.

#### Post-initialise
This is the last point at which a subsystem should initialise itself. After this stage, the subsystem should be
considered fully initialised. If a subsystem must depend immediately on other initialised subsystems, interact
with them here. This occurs after engine assets have been loaded.

#### Why is this not ideal?
- Most subsystems actually have an implicit undocumented dependency on `TimeSubsystem` and `ConfigurationSubsystem`.
  These subsystems are hard-coded to always run first during engine start-up and as-such break the principle of
  subsystem independence (subsystems should be allowed to initialise in any order within the same stage).
- These implicit dependencies prevent us from initialising subsystems in parallel, which is limiting potential 
  start-up performance.
- Currently, all subsystems are actually initialised in the sequence you see above for each stage.
  This has the potential to harbour further implicit dependencies that we are yet unaware of.
- (It's also a blocker for migrating to use Gestalt-DI, which requires dependencies to declared up-front.)

#### Potential Improvements
- Change `TimeSubsystem` and `ConfigurationSubsystem` to be classified as managers. This would allow them to initialise
  in sequence after `ModuleManager` but before subsystems' `initialise()`.

## Revised Start-Up Sequence (provisional)
```mermaid
graph TD;
    PreInitialise[Pre-Initialise]
    subgraph InitialiseManagers[Initialise Managers]
        ModuleManager --> ModuleTypeRegistry --> ReflectFactory --> CopyStrategyLibrary --> TypeHandlerLibrary
        TypeHandlerLibrary --> ModuleAwareAssetTypeHandler --> AssetManager
    end
    subgraph Initialise
        ConfigurationSubsystem
        TimeSubsystem
        OtherSubsystems[Other Subsystems...]
        MonitoringSubsystem
        PhysicsSubsystem
        CommandSubsystem
        NetworkSubsystem
        WorldGenerationSubsystem
        GameSubsystem
        I18nSubsystem
        TelemetrySubsystem
    end
    InitialiseAssets[Initialise Assets]
    PostInitialise[Post-Initialise]

    PreInitialise --> ModuleManager
    AssetManager --> Initialise
    Initialise --> InitialiseAssets --> PostInitialise
```

### `StateLoading` process order

[`StateLoading`](../../engine/src/main/java/org/terasology/engine/core/modes/StateLoading.java) performs an initial loading sequence, switches to the new game context, and then adds a second set of post-context loading processes. The tables below describe the current client and host order; they do not assert that every difference is intentional.

Step numbers are positional within each column. A dash means that the corresponding process is absent at that position.

| Initial step | Client | Host |
|---:|---|---|
| 1 | `JoinServer` | `RegisterMods` |
| 2 | `InitialiseRendering`\* | `InitialiseRendering`\* |
| 3 | `InitialiseEntitySystem` | `InitialiseEntitySystem` |
| 4 | `RegisterBlocks` | `RegisterBlocks` |
| 5 | `InitialiseGraphics`\* | `InitialiseGraphics`\* |
| 6 | `LoadExtraBlockData` | `InitialiseComponentSystemManager` |
| 7 | `InitialiseComponentSystemManager` | `InitialiseCommandSystem` |
| 8 | `InitialiseCommandSystem` | `LoadExtraBlockData` |
| 9 | `InitialiseRemoteWorld` | `InitialiseWorld` |
| 10 | `InitialisePhysics` | `InitialisePhysics` |
| 11 | `SwitchToContextStep` | `SwitchToContextStep` |
| 12 | `AddClientPostLoadProcessesStep` | `AddHostPostLoadProcessesStep` |

| Post-context step | Client | Host |
|---:|---|---|
| 1 | `ConfigureEntitySystem` | `ConfigureEntitySystem` |
| 2 | `InitialiseBlocks` | `InitialiseBlocks` |
| 3 | `LoadPrefabs` | `LoadPrefabs` |
| 4 | `RegisterSystems` | `RegisterSystems` |
| 5 | `RegisterInputSystem`\* | `RegisterInputSystem`\* |
| 6 | `RegisterRemoteWorldSystems` | `RegisterWorldSystems` |
| 7 | `RegisterBlockFamilies` | `RegisterBlockFamilies` |
| 8 | `ProcessBlockPrefabs` | `ProcessBlockPrefabs` |
| 9 | `InitialiseSystems` | `InitialiseSystems` |
| 10 | `PreBeginSystems` | `PreBeginSystems` |
| 11 | `CreateRemoteWorldEntity` | `LoadEntities` |
| 12 | `InitialiseBlockTypeEntities` | `InitialiseBlockTypeEntities` |
| 13 | `InitialiseRecordAndReplay` | `CreateWorldEntity` |
| 14 | `PostBeginSystems` | `InitialiseWorldGenerator` |
| 15 | `SetupRemotePlayer` | `InitialiseRecordAndReplay` |
| 16 | `AwaitCharacterSpawn` | `PostBeginSystems` |
| 17 | `PrepareWorld` | `SetupLocalPlayer`\*\* |
| 18 | — | `AwaitCharacterSpawn`\*\* |
| 19 | — | `PrepareWorld` |

\* Skipped in headless mode.

\*\* Included only when the host has a local client.

In server modes, `StartServer` runs immediately before `PostBeginSystems`. The separate question of whether the remaining client/host ordering differences are intentional, and documentation of every network execution mode, remains open.