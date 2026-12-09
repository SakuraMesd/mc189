package mc189.loader;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;

/** Серверные мировые координаты точек; только рамка, блоки не меняет. */
final class BuilderSelection {
    static int[] first, second;

    static void clear() { first = null; second = null; }

    /** Два флага 0/1, после каждого установленного — три i32 big-endian. */
    static void onPayload(byte[] data) {
        int[][] points = new int[2][];
        int at = 0;
        for (int i = 0; i < 2; i++) {
            if (at >= data.length) return;
            int present = data[at++] & 255;
            if (present > 1) return;
            if (present == 1) {
                if (data.length - at < 12) return;
                points[i] = new int[] {Tall.i32(data, at), Tall.i32(data, at + 4), Tall.i32(data, at + 8)};
                at += 12;
            }
        }
        if (at != data.length) return;
        first = points[0]; second = points[1];
    }

    static void edge(double x, double y, double z, double xx, double yy, double zz) {
        GL11.glVertex3d(x, y, z); GL11.glVertex3d(xx, yy, zz);
    }

    static void box(int[] a, int[] b, double[] camera) {
        double x = Math.min(a[0], b[0]) - camera[0], xx = Math.max(a[0], b[0]) + 1.0 - camera[0];
        double y = Math.min(a[1], b[1]) - (double) Tall.wy - camera[1], yy = Math.max(a[1], b[1]) + 1.0 - Tall.wy - camera[1];
        double z = Math.min(a[2], b[2]) - camera[2], zz = Math.max(a[2], b[2]) + 1.0 - camera[2];
        GL11.glBegin(GL11.GL_LINES);
        edge(x,y,z,xx,y,z); edge(x,y,zz,xx,y,zz); edge(x,yy,z,xx,yy,z); edge(x,yy,zz,xx,yy,zz);
        edge(x,y,z,x,yy,z); edge(xx,y,z,xx,yy,z); edge(x,y,zz,x,yy,zz); edge(xx,y,zz,xx,yy,zz);
        edge(x,y,z,x,y,zz); edge(xx,y,z,xx,y,zz); edge(x,yy,z,x,yy,zz); edge(xx,yy,z,xx,yy,zz);
        GL11.glEnd();
    }

    static void render(float partial) {
        int[] a = first, b = second;
        if (a == null && b == null) return;
        try {
            double[] camera = Space.camera(partial);
            int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
            GL11.glPushAttrib(GL11.GL_ALL_ATTRIB_BITS);
            try {
                GL13.glActiveTexture(GL13.GL_TEXTURE1); GL11.glDisable(GL11.GL_TEXTURE_2D);
                GL13.glActiveTexture(GL13.GL_TEXTURE0);
                GL11.glDisable(GL11.GL_TEXTURE_2D); GL11.glDisable(GL11.GL_LIGHTING);
                GL11.glDisable(GL11.GL_FOG); GL11.glEnable(GL11.GL_BLEND);
                GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
                GL11.glDepthMask(false); GL11.glLineWidth(2f);
                if (a != null && b != null) { GL11.glColor4f(0.25f, 0.8f, 1f, 0.85f); box(a,b,camera); }
                else { GL11.glColor4f(1f, 0.8f, 0.2f, 0.9f); box(a == null ? b : a, a == null ? b : a,camera); }
            } finally { GL11.glPopAttrib(); GL13.glActiveTexture(activeTexture); }
        } catch (Throwable t) { System.err.println("[builder] рамка выделения: " + t); clear(); }
    }

    private BuilderSelection() {}
}
