package mc189.loader;

import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL20;

import java.nio.FloatBuffer;

/**
 * Мини-игра «Хамелеон»: игрок затенён так же, как блоки, — по сторонам света (верх 1, север и юг 0,8, запад и восток
 * 0,6, низ 0,5; повёрнутая грань — между ними), а не лампами игры, как обычно сущности. Вершинная программа на время
 * RenderPlayer.doRender; дальше (текстура, свет места, туман) всё рисует сама игра. Не собралась — как в игре.
 */
public final class ArenaShade {
    static final String VERTEX = "#version 120\n"
            + "uniform mat3 cam;\n"
            + "void main() {\n"
            + "  vec4 eye = gl_ModelViewMatrix * gl_Vertex;\n"
            + "  gl_Position = gl_ProjectionMatrix * eye;\n"
            + "  vec3 n = normalize(gl_NormalMatrix * gl_Normal) * cam;\n" // из глаз камеры — в мир
            + "  vec3 q = n * n;\n"
            + "  float f = q.x * 0.6 + q.z * 0.8 + q.y * (n.y > 0.0 ? 1.0 : 0.5);\n"
            + "  gl_FrontColor = vec4(gl_Color.rgb * f, gl_Color.a);\n"
            + "  gl_BackColor = gl_FrontColor;\n"
            + "  gl_TexCoord[0] = gl_TextureMatrix[0] * gl_MultiTexCoord0;\n"
            + "  gl_TexCoord[1] = gl_TextureMatrix[1] * gl_MultiTexCoord1;\n"
            + "  gl_FogFragCoord = abs(eye.z);\n"
            + "}\n";
    /** −1 — ещё не собирали, 0 — не собралась */
    static int prog = -1, uCam;
    static boolean active;
    public static volatile boolean hooked;
    static final FloatBuffer MV = BufferUtils.createFloatBuffer(16), M3 = BufferUtils.createFloatBuffer(9);

    static void build() {
        prog = 0;
        try {
            int s = GL20.glCreateShader(GL20.GL_VERTEX_SHADER);
            GL20.glShaderSource(s, VERTEX);
            GL20.glCompileShader(s);
            if (GL20.glGetShaderi(s, GL20.GL_COMPILE_STATUS) == GL11.GL_FALSE) throw new IllegalStateException(GL20.glGetShaderInfoLog(s, 500));
            int p = GL20.glCreateProgram();
            GL20.glAttachShader(p, s);
            GL20.glLinkProgram(p);
            if (GL20.glGetProgrami(p, GL20.GL_LINK_STATUS) == GL11.GL_FALSE) throw new IllegalStateException(GL20.glGetProgramInfoLog(p, 500));
            uCam = GL20.glGetUniformLocation(p, "cam");
            prog = p;
        } catch (Throwable t) {
            System.err.println("[arena] тени игрока как у блоков не вышли: " + t);
        }
    }

    /** Вшито в начало RenderPlayer.doRender (после проверки НПС): матрица вида сейчас — чистая камера. */
    public static void begin() {
        if (!Arena.on) return;
        if (prog < 0) build();
        if (prog == 0) return;
        MV.clear();
        GL11.glGetFloat(GL11.GL_MODELVIEW_MATRIX, MV);
        M3.clear();
        for (int c = 0; c < 3; c++)
            for (int r = 0; r < 3; r++) M3.put(MV.get(c * 4 + r));
        M3.flip();
        GL20.glUseProgram(prog);
        GL20.glUniformMatrix3(uCam, false, M3);
        active = true;
    }

    /** Вшито перед каждым выходом из RenderPlayer.doRender и перед рисованием ника. */
    public static void end() {
        if (!active) return;
        active = false;
        GL20.glUseProgram(0);
    }

    private ArenaShade() {}
}
