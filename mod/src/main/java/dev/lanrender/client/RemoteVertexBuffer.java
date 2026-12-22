package dev.lanrender.client;

/** Implemented by com.mojang.blaze3d.vertex.VertexBuffer through a mixin. */
public interface RemoteVertexBuffer {
    MeshSnapshot lanrender$snapshot();

    void lanrender$setSnapshot(MeshSnapshot snapshot);

    LocalTerrainMesh lanrender$localTerrainMesh();

    void lanrender$setLocalTerrainMesh(LocalTerrainMesh mesh);

    long lanrender$meshId();

    int lanrender$revision();

    long lanrender$uploadedEpoch();

    int lanrender$uploadedRevision();

    void lanrender$markUploaded(long epoch, int revision);

    void lanrender$clearUploaded();
}
