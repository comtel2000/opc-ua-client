# OPC UA PackML Sample Server

A small OPC UA server (Eclipse Milo 0.6) that exposes one packaging machine following the
**OPC UA PackML companion specification (OPC 30050, model version 1.01)**, which maps
ISA-TR88.00.02 (PackML) onto OPC UA.

The PackML types are not modelled by hand. The server loads the official, unchanged
[`Opc.Ua.PackML.NodeSet2.xml`](https://github.com/OPCFoundation/UA-Nodeset/tree/latest/PackML)
and creates the machine as an instance of `PackMLBaseObjectType` from that type definition.

## Build and run

Requires JDK 8 or newer and Maven.

```shell
mvn -pl opcua-packml-server -am package
java -jar opcua-packml-server/target/opc-ua-packml-server-jar-with-dependencies.jar
```

Endpoint: `opc.tcp://localhost:4840/packml` (SecurityPolicy None, anonymous).

| System property         | Default          | Meaning                                                 |
| ----------------------- | ---------------- | ------------------------------------------------------- |
| `packml.port`           | `4840`           | TCP port                                                |
| `packml.machine`        | `FillingMachine` | Browse name and NodeId of the machine object            |
| `packml.actingStateMs`  | `2000`           | Time an acting state (Starting, Stopping, …) takes      |

Try it with the OPC UA client of this repository, UaExpert or any other client:

1. Browse `Objects/FillingMachine/BaseStateMachine/MachineState` and call **Reset**.
   The machine goes Stopped → Resetting → Idle.
2. Call `…/MachineState/ExecuteState/`**Start** (pass an empty `Parameter` array). The machine
   goes Starting → Execute, `Status/CurMachSpeed` ramps up and `Admin/ProdProcessedCount` counts.
3. Try **Hold/Unhold**, **Suspend/Unsuspend**, **ToComplete** then **Reset**, **Stop**, **Abort/Clear**,
   **SetMachSpeed**, **SetUnitMode** (1 Produce, 2 Maintenance, 3 Manual).
4. `SetInterlock(InterlockId, true)` while in Execute suspends the machine (starved). Releasing all
   interlocks resumes production automatically.

A command that is not valid in the current state is rejected with `Bad_InvalidState`.

## What a PackML compatible server has to look like

### 1. Namespaces

| Namespace                                | Content                                                                 |
| ---------------------------------------- | ----------------------------------------------------------------------- |
| `http://opcfoundation.org/UA/` (ns 0)    | Base types: `FiniteStateMachineType`, `StateType`, `AnalogItemType`, …  |
| `http://opcfoundation.org/UA/PackML/`    | The PackML types, loaded unchanged from the official NodeSet2 file     |
| your own namespace, here `urn:comtel2000:opcua:packml-sample` | The machine instance(s)                       |

* The PackML namespace URI must be in the server's NamespaceArray and its types must keep the
  NodeIds of the nodeset (only the namespace index is assigned by the server). Clients identify
  PackML machines by `HasTypeDefinition` → `PackMLBaseObjectType` in that namespace, not by name.
* PackML 1.01 only requires the base namespace (`RequiredModel http://opcfoundation.org/UA/ 1.04.6`).
  It does **not** depend on the DI (Devices) companion specification.
* The nodeset also brings its namespace metadata object (Server/Namespaces) and the binary
  TypeDictionary, so generic clients can decode the PackML structures.
* Instances belong in a vendor namespace, never in the PackML namespace.

### 2. The machine object (`PackMLBaseObjectType`)

Each PackML unit/machine is one object of `PackMLBaseObjectType` (or a vendor subtype), reachable
from the Objects folder.

```
FillingMachine                      PackMLBaseObjectType
├── Admin              (mandatory)  PackMLAdminObjectType
├── Status             (mandatory)  PackMLStatusObjectType
├── BaseStateMachine   (mandatory)  PackMLBaseStateMachineType
├── SetMachSpeed()     (mandatory)  RequestedMachineSpeed: Float
├── SetParameter()     (mandatory)  Parameter: PackMLDescriptorDataType[]
├── SetProduct()       (mandatory)  Product: PackMLProductDataType[]
├── SetUnitMode()      (mandatory)  RequestedMode: Int32
├── RemoteCommand()    (optional)   RemoteInterface: PackMLRemoteInterfaceDataType[]
├── SetInterlock()     (optional)   InterlockId: Int32, State: Boolean
├── PackMLVersion      (optional)   "TR88.00.02-2015"
└── TagID              (optional)   String
```

**Status** (PackMLStatusObjectType), mandatory members: `UnitModeCurrent`, `UnitSupportedModes`,
`MachSpeed` and `CurMachSpeed` (AnalogItemType with EURange), `EquipmentBlocked`, `EquipmentStarved`.
Optional: `StateRequested`, `StateChangeInProcess`, `UnitModeRequested`, `UnitModeChangeInProcess`,
`MaterialInterlock[]` / `MaterialInterlocked`, `Parameter[]`, `Product[]`, `RemoteParameter[]`.

**Admin** (PackMLAdminObjectType), everything optional: production counters
`ProdProcessedCount[]`, `ProdDefectiveCount[]`, `ProdConsumedCount[]` (PackMLCountDataType),
`Alarm[]`, `AlarmHistory[]`, `Warning[]`, `StopReason` (PackMLAlarmDataType) with their `…Extent`,
`AccTimeSinceReset`, `MachDesignSpeed`, `ModeCurrentTime[]`, `ModeCumulativeTime[]`,
`StateCurrentTime[,]`, `StateCumulativeTime[,]`, `Parameter[]`.

### 3. State machine hierarchy

The flat 17-state ISA-88 model is split into three nested `FiniteStateMachineType` subtypes.
Each level has its own `CurrentState` (with `Id` pointing to the state object of the type),
`AvailableStates` and `AvailableTransitions`. The Cause methods live on the level whose
transitions they trigger.

```
BaseStateMachine            PackMLBaseStateMachineType      methods: Abort, Clear
│  states: Aborting(8), Aborted(9), Cleared(19)
└── MachineState            PackMLMachineStateMachineType   methods: Stop, Reset   (sub state machine of Cleared)
    │  states: Clearing(1), Stopped(2), Stopping(7), Running(18)
    └── ExecuteState        PackMLExecuteStateMachineType   methods: Start, Hold, Unhold, Suspend,
                                                                     Unsuspend, Reset, ToComplete
                                                                     (sub state machine of Running)
          states: Resetting(15), Idle(4), Starting(3), Execute(6), Completing(16), Complete(17),
                  Holding(10), Held(11), Unholding(12), Suspending(13), Suspended(5), Unsuspending(14)
```

So "Execute" reads as BaseStateMachine = `Cleared`, MachineState = `Running`,
ExecuteState = `Execute`. While a parent state is not active, the sub state machine has no current
state (this server returns a null value), e.g. in `Aborted` both MachineState and ExecuteState are empty.

The numbers are the `StateNumber` values of the nodeset, identical to the PackML `StateCurrent`
numbers of TR88.

| Command    | Method on      | Allowed in                                              | Goes to      |
| ---------- | -------------- | ------------------------------------------------------- | ------------ |
| Reset      | MachineState   | Stopped                                                 | Resetting    |
| Reset      | ExecuteState   | Complete                                                | Resetting    |
| Start      | ExecuteState   | Idle                                                    | Starting     |
| Stop       | MachineState   | any state of Running                                    | Stopping     |
| Hold       | ExecuteState   | Execute, Starting, Suspending, Suspended, Unsuspending, Unholding | Holding |
| Unhold     | ExecuteState   | Held                                                    | Unholding    |
| Suspend    | ExecuteState   | Execute                                                 | Suspending   |
| Unsuspend  | ExecuteState   | Suspended                                               | Unsuspending |
| ToComplete | ExecuteState   | Execute                                                 | Completing   |
| Abort      | BaseStateMachine | any state of Cleared                                  | Aborting     |
| Clear      | BaseStateMachine | Aborted                                               | Clearing     |

Acting states complete on their own ("state complete"): Resetting → Idle, Starting → Execute,
Completing → Complete, Holding → Held, Unholding → Execute, Suspending → Suspended,
Unsuspending → Execute, Stopping → Stopped, Clearing → Stopped, Aborting → Aborted.

### 4. Unit modes

`Status/UnitSupportedModes` holds the NodeId of the enumeration DataType that lists the supported
modes, and `Status/UnitModeCurrent` uses that DataType. The nodeset defines
`ProductionMaintenanceModeEnum` (0 Invalid, 1 Produce, 2 Maintenance, 3 Manual). A machine with
other modes defines its own enumeration (subtype of Enumeration) in its vendor namespace and points
`UnitSupportedModes` to it. Modes are changed with `SetUnitMode`; this sample accepts a mode change in
Stopped, Idle and Aborted only.

## Implementation notes

* `nodeset/NodeSetLoader` is a small, generic NodeSet2 XML loader for Milo 0.6 (namespace
  remapping, aliases, all node classes, values of common built-in types and of
  Argument/EnumValueType/Range/EUInformation). It also registers new ReferenceTypes such as
  `HasInterlock` with the server.
* `PackMLMachineNamespace` instantiates `PackMLBaseObjectType` with Milo's `NodeFactory`, including
  the optional members, binds the methods and runs a tiny production simulation.
* `PackMLStateMachine` is the ISA-88 state model, independent of OPC UA.

Limitations of the sample: SecurityPolicy None only, no TransitionEvents and no `LastTransition`,
no `StateCurrentTime`/`StateCumulativeTime` (2-dimensional arrays are not supported by the Milo 0.6
encoder), and the same states are available in every unit mode.
