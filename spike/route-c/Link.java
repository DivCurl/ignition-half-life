/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 */

import com.dylibso.chicory.runtime.ByteArrayMemory;
import com.dylibso.chicory.runtime.GlobalInstance;
import com.dylibso.chicory.runtime.HostFunction;
import com.dylibso.chicory.runtime.ImportGlobal;
import com.dylibso.chicory.runtime.ImportMemory;
import com.dylibso.chicory.runtime.ImportTable;
import com.dylibso.chicory.runtime.ImportValues;
import com.dylibso.chicory.runtime.Instance;
import com.dylibso.chicory.runtime.Memory;
import com.dylibso.chicory.runtime.TableInstance;
import com.dylibso.chicory.wasi.WasiOptions;
import com.dylibso.chicory.wasi.WasiPreview1;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import com.dylibso.chicory.wasm.types.Export;
import com.dylibso.chicory.wasm.types.ExternalType;
import com.dylibso.chicory.wasm.types.FunctionImport;
import com.dylibso.chicory.wasm.types.GlobalImport;
import com.dylibso.chicory.wasm.types.Import;
import com.dylibso.chicory.wasm.types.MemoryLimits;
import com.dylibso.chicory.wasm.types.MutabilityType;
import com.dylibso.chicory.wasm.types.Table;
import com.dylibso.chicory.wasm.types.TableLimits;
import com.dylibso.chicory.wasm.types.ValType;
import com.dylibso.chicory.wasm.types.Value;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Route C spike: a minimal dynamic linker for WebAssembly shared modules (wasm-ld -shared, the
 * dylink.0 convention) on Chicory. Every module gets the same memory, function table and stack
 * pointer; each gets its own data area and table slots; function imports resolve to whichever
 * loaded module exports the name; GOT.mem / GOT.func globals hold data addresses and table slots.
 *
 * java -cp CHICORY_JARS Link.java <module.so>... -- <module> <export> [i32 args...]
 * ("@SYMBOL" as an argument passes that function's table slot, as dlsym would).
 */
public class Link {

    static final class Lib {
        final String name;
        final WasmModule module;
        Instance inst;
        int memBase, memSize, tableBase, tableSize;
        final Map<String, Integer> funcs = new HashMap<>(), globals = new HashMap<>();

        Lib(String name, WasmModule module) {
            this.name = name;
            this.module = module;
        }
    }

    final Memory memory = new ByteArrayMemory(new MemoryLimits(64, 65536));
    final TableInstance table = new TableInstance(new Table(ValType.FuncRef, new TableLimits(1, TableLimits.LIMIT_MAX)), Value.REF_NULL_VALUE);
    final GlobalInstance stackPointer;
    final List<Lib> libs = new ArrayList<>();
    final Map<String, Lib> funcOwner = new LinkedHashMap<>();
    final Map<String, GlobalInstance> gotMem = new HashMap<>(), gotFunc = new HashMap<>();
    final Map<String, Integer> slots = new HashMap<>();
    final HostFunction[] wasi;
    int memTop;
    long hostCalls;

    Link() {
        // The stack: 1 MB from 1 KB up (grows down); module data and the heap come after it
        memTop = 1024 + (1 << 20);
        stackPointer = new GlobalInstance(memTop, 0, ValType.I32, MutabilityType.Var);
        wasi = WasiPreview1.builder().withOptions(WasiOptions.builder().inheritSystem().build()).build().toHostFunctions();
    }

    /** dylink.0's memory info: {memSize, memAlign (log2), tableSize, tableAlign}. */
    static int[] dylink(byte[] b) {
        int[] p = {8};
        while (p[0] < b.length) {
            int id = b[p[0]++];
            int size = (int) uleb(b, p), end = p[0] + size;
            if (id == 0) {
                int nl = (int) uleb(b, p);
                String name = new String(b, p[0], nl);
                p[0] += nl;
                if (name.equals("dylink.0")) {
                    while (p[0] < end) {
                        int type = b[p[0]++];
                        int len = (int) uleb(b, p), next = p[0] + len;
                        if (type == 1) {
                            return new int[] {(int) uleb(b, p), (int) uleb(b, p), (int) uleb(b, p), (int) uleb(b, p)};
                        }
                        p[0] = next;
                    }
                }
            }
            p[0] = end;
        }
        throw new IllegalArgumentException("not a shared module (no dylink.0)");
    }

    static long uleb(byte[] b, int[] p) {
        long r = 0;
        int shift = 0;
        while (true) {
            int x = b[p[0]++] & 0xff;
            r |= (long) (x & 0x7f) << shift;
            if ((x & 0x80) == 0) {
                return r;
            }
            shift += 7;
        }
    }

    Lib load(Path path) throws Exception {
        byte[] bytes = Files.readAllBytes(path);
        int[] info = dylink(bytes);
        Lib lib = new Lib(path.getFileName().toString(), Parser.parse(bytes));
        lib.memSize = info[0];
        lib.tableSize = info[2];
        // Data area: from the shared libc's allocator once it's loaded (the heap is in use then),
        // else below the heap
        int align = 1 << info[1];
        Lib libc = funcOwner.get("aligned_alloc");
        if (libc != null && lib.memSize > 0) {
            lib.memBase = (int) call("aligned_alloc", Math.max(align, 16), (lib.memSize + 15) & ~15)[0];
            memory.fill((byte) 0, lib.memBase, lib.memBase + lib.memSize);
        } else {
            lib.memBase = (memTop + align - 1) & -align;
            memTop = lib.memBase + lib.memSize;
            int pages = (memTop + 0xffff) >>> 16;
            if (memory.pages() < pages) {
                memory.grow(pages - memory.pages());
            }
        }
        lib.tableBase = table.size();
        if (lib.tableSize > 0) {
            table.grow(lib.tableSize, Value.REF_NULL_VALUE, null);
        }

        ImportValues.Builder iv = ImportValues.builder();
        for (int i = 0; i < lib.module.importSection().importCount(); i++) {
            Import im = lib.module.importSection().getImport(i);
            String mod = im.module(), name = im.name();
            switch (im.importType()) {
                case FUNCTION -> {
                    if (mod.equals("wasi_snapshot_preview1")) {
                        for (HostFunction h : wasi) {
                            if (h.name().equals(name)) {
                                iv.addFunction(h);
                            }
                        }
                    } else {
                        var type = lib.module.typeSection().getType(((FunctionImport) im).typeIndex());
                        iv.addFunction(new HostFunction(mod, name, type, (inst, args) -> {
                            hostCalls++;
                            return call(name, args);
                        }));
                    }
                }
                case GLOBAL -> {
                    GlobalImport g = (GlobalImport) im;
                    GlobalInstance gi = switch (mod + "." + name) {
                        case "env.__memory_base" -> new GlobalInstance(lib.memBase, 0, ValType.I32, MutabilityType.Const);
                        case "env.__table_base" -> new GlobalInstance(lib.tableBase, 0, ValType.I32, MutabilityType.Const);
                        case "env.__stack_pointer" -> stackPointer;
                        default -> {
                            if (mod.equals("GOT.mem")) {
                                yield gotMem.computeIfAbsent(name, k -> new GlobalInstance(0, 0, ValType.I32, MutabilityType.Var));
                            }
                            if (mod.equals("GOT.func")) {
                                yield gotFunc.computeIfAbsent(name, k -> new GlobalInstance(0, 0, ValType.I32, MutabilityType.Var));
                            }
                            throw new IllegalStateException(lib.name + ": unknown global import " + mod + "." + name);
                        }
                    };
                    iv.addGlobal(new ImportGlobal(mod, name, gi));
                }
                case MEMORY -> iv.addMemory(new ImportMemory(mod, name, memory));
                case TABLE -> iv.addTable(new ImportTable(mod, name, table));
                default -> throw new IllegalStateException(lib.name + ": unsupported import " + mod + "." + name + " " + im.importType());
            }
        }
        lib.inst = Instance.builder(lib.module).withImportValues(iv.build()).withStart(false).build();
        for (int i = 0; i < lib.module.exportSection().exportCount(); i++) {
            Export e = lib.module.exportSection().getExport(i);
            if (e.exportType() == ExternalType.FUNCTION) {
                lib.funcs.put(e.name(), e.index());
                funcOwner.putIfAbsent(e.name(), lib);
            } else if (e.exportType() == ExternalType.GLOBAL) {
                lib.globals.put(e.name(), (int) lib.inst.global(e.index()).getValue());
            }
        }
        libs.add(lib);
        resolveGot();
        if (lib.funcs.containsKey("__wasm_apply_data_relocs")) {
            lib.inst.export("__wasm_apply_data_relocs").apply();
        }
        if (lib.funcs.containsKey("__wasm_call_ctors")) {
            lib.inst.export("__wasm_call_ctors").apply();
        }
        System.out.printf("loaded %-10s data %6d bytes at %8d, table %4d slots at %4d, %d imports%n", lib.name,
                lib.memSize, lib.memBase, lib.tableSize, lib.tableBase, lib.module.importSection().importCount());
        if (System.getenv("LINK_DUMP") != null) {
            System.out.println("  exports: " + lib.funcs.keySet() + " data: " + lib.globals.keySet());
            StringBuilder sb = new StringBuilder("  imports:");
            for (int i = 0; i < lib.module.importSection().importCount(); i++) {
                Import im = lib.module.importSection().getImport(i);
                if (!im.module().equals("wasi_snapshot_preview1")) {
                    sb.append(' ').append(im.module()).append('.').append(im.name());
                }
            }
            System.out.println(sb);
        }
        return lib;
    }

    /** Fills the GOT entries whose symbols are defined now. */
    void resolveGot() {
        for (var e : gotMem.entrySet()) {
            for (Lib l : libs) {
                Integer off = l.globals.get(e.getKey());
                if (off != null) {
                    e.getValue().setValue(l.memBase + off);
                    break;
                }
            }
        }
        for (var e : gotFunc.entrySet()) {
            if (funcOwner.containsKey(e.getKey())) {
                e.getValue().setValue(slot(e.getKey()));
            }
        }
    }

    /** A function's table slot (its "address"), added on first use. */
    int slot(String name) {
        return slots.computeIfAbsent(name, n -> {
            Lib l = funcOwner.get(n);
            if (l == null) {
                throw new IllegalStateException("undefined function " + n);
            }
            int s = table.size();
            table.grow(1, Value.REF_NULL_VALUE, null);
            table.setRef(s, l.funcs.get(n), l.inst);
            return s;
        });
    }

    long[] call(String name, long... args) {
        Lib l = funcOwner.get(name);
        if (l == null) {
            throw new IllegalStateException("undefined function " + name);
        }
        return l.inst.export(name).apply(args);
    }

    public static void main(String[] a) throws Exception {
        Link link = new Link();
        int i = 0;
        for (; i < a.length && !a[i].equals("--"); i++) {
            link.load(Path.of(a[i]));
        }
        String fn = a[i + 2];
        long[] args = new long[a.length - i - 3];
        for (int k = 0; k < args.length; k++) {
            String s = a[i + 3 + k];
            args[k] = s.startsWith("@") ? link.slot(s.substring(1))
                    : s.startsWith("malloc:") ? link.call("calloc", 1, Long.parseLong(s.substring(7)))[0]
                    : Long.parseLong(s);
        }
        long t = System.nanoTime();
        long[] r = link.call(fn, args);
        System.out.printf("%s -> %s (%.1f ms, %d calls through the host)%n", fn, r == null || r.length == 0 ? "void" : r[0],
                (System.nanoTime() - t) / 1e6, link.hostCalls);
        // the first buffer argument as 32-bit words (a table the call filled)
        for (int k = 0; k < args.length; k++) {
            if (a[i + 3 + k].startsWith("malloc:")) {
                int n = Integer.parseInt(a[i + 3 + k].substring(7)) / 4, nonzero = 0;
                StringBuilder sb = new StringBuilder();
                for (int w = 0; w < n; w++) {
                    int v = link.memory.readInt((int) args[k] + 4 * w);
                    nonzero += v != 0 ? 1 : 0;
                    if (w < 12) {
                        sb.append(v).append(' ');
                    }
                }
                System.out.println("buffer: " + nonzero + " of " + n + " words set; first: " + sb);
            }
        }
    }
}
