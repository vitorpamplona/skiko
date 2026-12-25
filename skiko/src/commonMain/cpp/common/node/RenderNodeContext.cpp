#include "node/RenderNodeContext.h"

namespace skiko {
namespace node {

RenderNodeContext::RenderNodeContext(bool measureDrawBounds, bool snapshotCache)
    : lightGeometry{}, lightInfo{}, lightVersion(0),
      measureDrawBounds(measureDrawBounds), snapshotCache(snapshotCache) {
}

void RenderNodeContext::setLightingInfo(
    const LightGeometry& lightGeometry,
    const LightInfo& lightInfo
) {
    if (this->lightGeometry.center == lightGeometry.center && this->lightGeometry.radius == lightGeometry.radius &&
        this->lightInfo.ambientShadowAlpha == lightInfo.ambientShadowAlpha &&
        this->lightInfo.spotShadowAlpha == lightInfo.spotShadowAlpha) {
        return;
    }
    this->lightVersion++;
    this->lightGeometry = lightGeometry;
    this->lightInfo = lightInfo;
}

} // namespace node
} // namespace skiko
