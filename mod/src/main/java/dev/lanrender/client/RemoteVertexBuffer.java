package dev.lanrender.client;

import dev.lanrender.protocol.Protocol;

/** Implemented by com.mojang.blaze3d.vertex.VertexBuffer through a mixin. */
public interface RemoteVertexBuffer {
    MeshSnapshot lanrender$snapshot();

    void lanrender$setSnapshot(MeshSnapshot snapshot);

    RemoteRenderer.StaticCacheKey lanrender$cachedKey();

    Protocol.DrawResult lanrender$cachedResult();

    void lanrender$cache(RemoteRenderer.StaticCacheKey key, Protocol.DrawResult result);
}
