/*
 * Copyright (C) 2026 Mike Dillmann (DivCurl)
 * GNU General Public License v3 or later; see LICENSE.
 */

import com.dylibso.chicory.compiler.internal.ByteClassCollector;
import com.dylibso.chicory.compiler.internal.Compiler;
import com.dylibso.chicory.wasm.Parser;
import com.dylibso.chicory.wasm.WasmModule;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.CodeSizeEvaluator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Which WebAssembly functions become JVM methods too large for HotSpot to JIT-compile
 * (8000 bytes of bytecode: -XX:+DontCompileHugeMethods, the default), and so run in the JVM's
 * bytecode interpreter for good. Compiles each module with Chicory's compiler, as the gateway does.
 *
 * java -cp CLASSPATH HugeMethods.java MODULE.so...
 */
public class HugeMethods {
    static final int HUGE = 8000;

    public static void main(String[] a) throws Exception {
        for (String path : a) {
            WasmModule m = Parser.parse(Files.readAllBytes(Path.of(path)));
            Map<String, byte[]> classes = Compiler.builder(m).withClassCollectorFactory(ByteClassCollector::new).build().compile().classBytes();
            List<long[]> huge = new ArrayList<>();
            for (byte[] bytes : classes.values()) {
                new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                    @Override
                    public MethodVisitor visitMethod(int access, String name, String desc, String sig, String[] ex) {
                        if (!name.startsWith("func_")) {
                            return null;
                        }
                        int func = Integer.parseInt(name.substring(5));
                        return new CodeSizeEvaluator(null) {
                            @Override
                            public void visitEnd() {
                                if (getMaxSize() > HUGE) {
                                    huge.add(new long[] {func, getMaxSize()});
                                }
                            }
                        };
                    }
                }, 0);
            }
            huge.sort((x, y) -> Long.compare(y[1], x[1]));
            System.out.printf("%s: %d methods over %d bytes%n", Path.of(path).getFileName(), huge.size(), HUGE);
            for (long[] h : huge) {
                String name = m.nameSection() != null ? m.nameSection().nameOfFunction((int) h[0]) : null;
                System.out.printf("  %7d  func_%d %s%n", h[1], h[0], name == null ? "" : name);
            }
        }
    }
}
