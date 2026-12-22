package dev.lanrender.client;

import dev.lanrender.client.arena.NextTerrainMesh;

/** Implemented by com.mojang.blaze3d.vertex.VertexBuffer through a mixin. */
public interface RemoteVertexBuffer {
    MeshSnapshot lanrender$snapshot();

    void lanrender$setSnapshot(MeshSnapshot snapshot);

    LocalTerrainMesh lanrender$localTerrainMesh();

    void lanrender$setLocalTerrainMesh(LocalTerrainMesh mesh);

    NextTerrainMesh lanrender$nextTerrainMesh();

    void lanrender$setNextTerrainMesh(NextTerrainMesh mesh);

    long lanrender$meshId();

    int lanrender$revision();

    long lanrender$uploadedEpoch();

    int lanrender$uploadedRevision();

    void lanrender$markUploaded(long epoch, int revision);

    void lanrender$clearUploaded();
}
