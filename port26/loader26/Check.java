package honoka.loader26;

import java.util.jar.*;
import org.objectweb.asm.*;
import org.objectweb.asm.util.CheckClassAdapter;

public final class Check {
    public static void main(String[] args) throws Exception {
        Agent agent = new Agent();
        var disabled = java.util.Set.copyOf(agent.off);
        int count = 0, changed = 0;
        try (JarFile jar = new JarFile(args[0])) {
            var entries = jar.entries();
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                if (!entry.getName().endsWith(".class")) continue;
                count++;
                String name = entry.getName().replaceFirst("[.]class$", "");
                byte[] bytes;
                try (var stream = jar.getInputStream(entry)) { bytes = stream.readAllBytes(); }
                byte[] output = agent.transform(null, name, null, null, bytes);
                if (output == null) continue;
                changed++;
                // Structural and data-flow checks without resolving client dependencies.
                new ClassReader(output).accept(new CheckClassAdapter(new ClassWriter(0), true),
                                               ClassReader.EXPAND_FRAMES);
            }
        }
        System.out.println("classes=" + count + " changed=" + changed);
        for (var p : Agent.patches) {
            if (disabled.contains(p.id())) {
                System.out.println(p.id() + " disabled");
                if (agent.applied.contains(p.id())) throw new AssertionError(p.id());
            } else if (!agent.applied.contains(p.id())) {
                throw new AssertionError("Missing or incompatible target: " + p.id());
            } else System.out.println("правка " + p.id() + ": класс найден, метод найден, применена");
        }
        if (!Agent.title("test").equals("Honoka 26.4.1")) throw new AssertionError();
    }
}
