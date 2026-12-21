import {
  get,
  patch,
  post,
  type IdempotencyOptions,
  type MatchOptions,
  type ReadOptions,
} from "./client";
import type {
  EntityId,
  EventCreateRequest,
  EventDetail,
  EventPage,
  EventQuery,
  EventUpdateRequest,
  InventoryQuery,
  InventorySnapshot,
  StationDetail,
  StationPage,
  StationPolicy,
  StationQuery,
  StationRides,
  StationRidesQuery,
  TruckCreateRequest,
  TruckItem,
  TruckPage,
  TruckQuery,
  UpdateStationPolicyRequest,
  UpdateStationRequest,
  UpdateTruckRequest,
} from "./types";

/* ------------------------------ 站点与策略 ------------------------------ */

/** GET /api/v1/stations */
export function listStations(
  query: StationQuery = {},
  options: ReadOptions = {},
) {
  return get<StationPage>("/stations", { query: { ...query }, ...options });
}

/** GET /api/v1/stations/{id} */
export function getStation(id: EntityId, options: ReadOptions = {}) {
  return get<StationDetail>(`/stations/${id}`, options);
}

/** PATCH /api/v1/stations/{id}（不可提交库存字段，须带 If-Match） */
export function updateStation(
  id: EntityId,
  body: UpdateStationRequest,
  options: MatchOptions,
) {
  return patch<StationDetail>(`/stations/${id}`, {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}

/** GET /api/v1/stations/{id}/policy */
export function getStationPolicy(id: EntityId, options: ReadOptions = {}) {
  return get<StationPolicy>(`/stations/${id}/policy`, options);
}

/** PATCH /api/v1/stations/{id}/policy */
export function updateStationPolicy(
  id: EntityId,
  body: UpdateStationPolicyRequest,
  options: MatchOptions,
) {
  return patch<StationPolicy>(`/stations/${id}/policy`, {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}

/* ------------------------------ 库存与曲线 ------------------------------ */

/** GET /api/v1/inventory */
export function getInventory(
  query: InventoryQuery = {},
  options: ReadOptions = {},
) {
  return get<InventorySnapshot>("/inventory", {
    query: { ...query },
    ...options,
  });
}

/** GET /api/v1/stations/{id}/rides */
export function getStationRides(
  id: EntityId,
  query: StationRidesQuery,
  options: ReadOptions = {},
) {
  return get<StationRides>(`/stations/${id}/rides`, {
    query: { ...query },
    ...options,
  });
}

/* ------------------------------ 作息事件 ------------------------------ */

/** GET /api/v1/events */
export function listEvents(query: EventQuery = {}, options: ReadOptions = {}) {
  return get<EventPage>("/events", { query: { ...query }, ...options });
}

/** POST /api/v1/events */
export function createEvent(
  body: EventCreateRequest,
  options: IdempotencyOptions,
) {
  return post<EventDetail>("/events", {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** GET /api/v1/events/{id} */
export function getEvent(id: EntityId, options: ReadOptions = {}) {
  return get<EventDetail>(`/events/${id}`, options);
}

/** PATCH /api/v1/events/{id} */
export function updateEvent(
  id: EntityId,
  body: EventUpdateRequest,
  options: MatchOptions,
) {
  return patch<EventDetail>(`/events/${id}`, {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}

/* ------------------------------ 调度车队 ------------------------------ */

/** GET /api/v1/trucks */
export function listTrucks(query: TruckQuery = {}, options: ReadOptions = {}) {
  return get<TruckPage>("/trucks", { query: { ...query }, ...options });
}

/** POST /api/v1/trucks */
export function createTruck(
  body: TruckCreateRequest,
  options: IdempotencyOptions,
) {
  return post<TruckItem>("/trucks", {
    body,
    idempotencyKey: options.idempotencyKey,
    signal: options.signal,
  });
}

/** PATCH /api/v1/trucks/{id} */
export function updateTruck(
  id: EntityId,
  body: UpdateTruckRequest,
  options: MatchOptions,
) {
  return patch<TruckItem>(`/trucks/${id}`, {
    body,
    ifMatch: options.ifMatch,
    signal: options.signal,
  });
}
