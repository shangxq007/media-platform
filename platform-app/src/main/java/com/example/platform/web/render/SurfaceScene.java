package com.example.platform.web.render;

import com.example.platform.artifact.contract.CameraMotion.Point;
import com.example.platform.artifact.contract.CameraMotion.Scale;
import java.util.List;
import java.util.Objects;

/** Bounded indexed triangles in a registered, right-handed Y-up reference frame. */
public record SurfaceScene(String title, String frameId, Scale scale, List<Mesh> meshes, List<Instance> instances) {
    public record Triangle(int a, int b, int c) {}
    public record Mesh(String name, List<Point> vertices, List<Triangle> triangles) {
        public Mesh {
            require(name != null && !name.isBlank() && name.length() <= 80, "Name each mesh");
            require(vertices != null && vertices.size() >= 3 && vertices.size() <= 2048, "Mesh vertex limit");
            require(triangles != null && !triangles.isEmpty() && triangles.size() <= 2048, "Mesh triangle limit");
            vertices = List.copyOf(vertices);
            triangles = List.copyOf(triangles);
            for (var face : triangles) {
                for (int index : List.of(face.a, face.b, face.c))
                    require(index >= 0 && index < vertices.size(), "Face refers to an absent vertex");
                require(face.a != face.b && face.b != face.c && face.a != face.c, "Degenerate face indices");
            }
        }
    }
    public enum Finish { SOLID, CHECKER }
    public record Instance(int mesh, Point translationM, double uniformScale, double yawDegrees,
                           String baseColor, Finish finish) {
        public Instance {
            Objects.requireNonNull(translationM, "translationM");
            Objects.requireNonNull(finish, "finish");
            require(uniformScale > 0 && uniformScale <= 100 && Double.isFinite(yawDegrees)
                    && Math.abs(yawDegrees) <= 360, "Invalid instance transform");
            require(baseColor != null && baseColor.matches("#[0-9a-fA-F]{6}"), "Expected sRGB #RRGGBB");
        }
    }
    public SurfaceScene {
        require(title != null && !title.isBlank() && title.length() <= 120, "Name the scene");
        require(frameId != null && frameId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,79}") && scale != null,
                "Declare the reference frame and scale");
        require(meshes != null && !meshes.isEmpty() && meshes.size() <= 16, "Scene mesh limit");
        require(instances != null && !instances.isEmpty() && instances.size() <= 32, "Scene instance limit");
        meshes = List.copyOf(meshes);
        instances = List.copyOf(instances);
        long faces = 0;
        for (var instance : instances) {
            require(instance.mesh >= 0 && instance.mesh < meshes.size(), "Missing mesh");
            faces += meshes.get(instance.mesh).triangles.size();
        }
        require(faces <= 4096, "Expanded scene triangle limit");
    }
    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalArgumentException(message);
    }
}
