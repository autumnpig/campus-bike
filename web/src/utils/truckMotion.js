import { pointOnRealRouteAtDistance } from "./realRouteGeometry.js";

// 保留尚未播放的路段。跨趟时先走完上一趟的剩余道路，车辆才能从卸车站继续出发。
export function updateMotion(previous, snapshot, speed) {
  const { route, expanded, distanceM, point } = snapshot;
  const legs = previous ? previous.legs.slice() : [];
  const last = previous?.snapshot;
  const sameTrip = route && last?.route?.tripId === route.tripId;
  function append(path, geometry, start, end) {
    if (end <= start) return;
    const tail = legs.at(-1);
    if (tail && tail.route.tripId === path.tripId) {
      legs[legs.length - 1] = { ...tail, end };
    } else {
      legs.push({ route: path, geometry, start, end });
    }
  }
  if (last && speed > 0) {
    if (last.route && !sameTrip) {
      append(last.route, last.expanded, last.distanceM, last.route.distanceM);
    }
    if (route) append(route, expanded, sameTrip ? last.distanceM : 0, distanceM);
  }
  const remaining = legs.reduce((sum, leg) => sum + leg.end - leg.start, 0);
  return {
    snapshot,
    legs,
    point: legs.length ? previous.point : point,
    // 校内限速 15 km/h。多个轮询周期合并到达时，在一个刷新周期内追上已确认的里程。
    metersPerSecond: Math.max(speed * 15 / 3.6, remaining),
  };
}

export function advanceMotion(motion, seconds) {
  let meters = seconds * motion.metersPerSecond;
  while (motion.legs.length) {
    const leg = motion.legs[0];
    if (meters < leg.end - leg.start) {
      leg.start += meters;
      motion.point = pointOnRealRouteAtDistance(leg.route, leg.geometry, leg.start);
      return;
    }
    meters -= leg.end - leg.start;
    motion.legs.shift();
  }
  motion.point = motion.snapshot.point;
}
