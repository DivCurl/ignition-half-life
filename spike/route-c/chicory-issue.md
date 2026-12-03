# Draft issue for Chicory (not filed)

For the owner to file at github.com/dylibso/chicory if they choose to.

---

**Title:** `call_indirect` through a table shared by several instances compares type indices across modules

**Version:** 1.7.5 (runtime and compiler)

**What happens.** With one `TableInstance` imported by several instances (dynamic linking of
`wasm-ld -shared` modules: every module imports `env.__indirect_function_table`), a
`call_indirect` in module A to a table element that belongs to module B fails with
`ChicoryException: indirect call type mismatch`, although the function types match.

**Why.** In `InterpreterMachine.CALL_INDIRECT` (and `RETURN_CALL_INDIRECT`):

```java
var refInstance = requireNonNullElse(table.instance(funcTableIdx), instance);
var type = refInstance.type(typeId);
var actualTypeIdx = refInstance.functionType(funcId);
verifyIndirectCallByTypeIdx(actualTypeIdx, typeId, refInstance.module().typeSection());
```

`typeId` is an index into the **caller's** type section, but it's compared with the callee's type
index and resolved in the **callee's** type section. When the two modules number their types
differently (they usually do), the check fails, or passes for the wrong type, and the arguments are
popped with the wrong signature. The compiler's `Shaded.callIndirect(args, typeId, funcIdx,
refInstance)` has the same comparison and doesn't receive the caller's module.

**Reproduction.** Two C files built with wasi-sdk 34 as shared modules (`clang
--target=wasm32-wasip1 -fPIC -fvisibility=default -shared`), loaded onto one memory and table: an
"engine" passing a struct of function pointers to a "game", which calls them. Any call from one
module to the other through a function pointer trips the check. (Our test harness:
`spike/route-c/` in ignition-half-life.)

**Suggested fix (interpreter, tested):**

```java
var actualTypeIdx = refInstance.functionType(funcId);
var type = refInstance == instance ? refInstance.type(typeId) : refInstance.type(actualTypeIdx);
if (refInstance == instance) {
    verifyIndirectCallByTypeIdx(actualTypeIdx, typeId, refInstance.module().typeSection());
} else if (!instance.type(typeId).equals(type)) {   // or TypeSection.crossModuleCanonicallyEquivalent
    throw new ChicoryException("indirect call type mismatch");
}
```

For the compiler, the generated code would pass the caller's expected `FunctionType` (or its
module's type section) to `callIndirect`, so the cross-instance case can be checked the same way.
