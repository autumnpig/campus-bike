-- 校骑潮汐本地演示快照，仿真暂停在 07:42。请在 MySQL 8 中执行，遇错停止。
-- 若 campus_bike 已存在，请先将下面两处库名改为新的名称。
SET NAMES utf8mb4;
SET @previous_time_zone = @@session.time_zone;
SET SESSION time_zone = '+08:00';
CREATE DATABASE `campus_bike` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `campus_bike`;

/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `campus_event` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(32) NOT NULL,
  `name` varchar(64) NOT NULL,
  `kind` varchar(32) NOT NULL,
  `local_time` varchar(16) NOT NULL,
  `lead_minutes` int NOT NULL DEFAULT '30',
  `weekdays` varchar(32) NOT NULL,
  `enabled` tinyint(1) NOT NULL DEFAULT '1',
  `targets_json` json NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`)
) ENGINE=InnoDB AUTO_INCREMENT=7 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (1,'E1','上课','CLASS_START','08:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S01\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S03\", \"targetValue\": 22}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S04\", \"targetValue\": 22}, {\"direction\": \"DEMAND\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S02\", \"targetValue\": 2}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S09\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S11\", \"targetValue\": 22}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S12\", \"targetValue\": 22}, {\"direction\": \"DEMAND\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S10\", \"targetValue\": 2}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S17\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S19\", \"targetValue\": 22}, {\"direction\": \"SUPPLY\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S20\", \"targetValue\": 22}, {\"direction\": \"DEMAND\", \"rationale\": \"库存较多的宿舍支援紧缺宿舍，教学楼将接收学生车辆，保留还车空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S18\", \"targetValue\": 2}]','2026-12-26 18:28:47');
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (2,'E2','图书馆开馆','LIBRARY_OPEN','09:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"开馆流向图书馆，优先补到出发端，图书馆允许提前腾位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S13\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"开馆流向图书馆，优先补到出发端，图书馆允许提前腾位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S10\", \"targetValue\": 2}]','2026-12-26 18:28:47');
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (3,'E3','下课','CLASS_END','12:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S06\", \"targetValue\": 18}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S03\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S04\", \"targetValue\": 4}, {\"direction\": \"SUPPLY\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S14\", \"targetValue\": 18}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S11\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S12\", \"targetValue\": 4}, {\"direction\": \"SUPPLY\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S22\", \"targetValue\": 18}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S19\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"下课从教学楼出发，食堂接收大量车辆，提前保留空位\", \"targetMode\": \"DELTA\", \"stationCode\": \"S20\", \"targetValue\": 4}]','2026-12-26 18:28:47');
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (4,'E4','午饭结束','MEAL','13:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S01\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S05\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"DELTA\", \"stationCode\": \"S06\", \"targetValue\": 10}, {\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S09\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S13\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"DELTA\", \"stationCode\": \"S14\", \"targetValue\": 10}, {\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S17\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S21\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"食堂成为出发站，宿舍与自习区即将有归还\", \"targetMode\": \"DELTA\", \"stationCode\": \"S22\", \"targetValue\": 10}]','2026-12-26 18:28:47');
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (5,'E5','晚饭','MEAL','18:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S06\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S03\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S04\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S07\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S14\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S11\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S12\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S15\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S22\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S19\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S20\", \"targetValue\": 28}, {\"direction\": \"DEMAND\", \"rationale\": \"教学区和场馆出发，避免向食堂提前集中车辆\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S23\", \"targetValue\": 24}]','2026-12-26 18:28:47');
INSERT INTO `campus_event` (`id`, `code`, `name`, `kind`, `local_time`, `lead_minutes`, `weekdays`, `enabled`, `targets_json`, `updated_at`) VALUES (6,'E6','图书馆闭馆','LIBRARY_CLOSE','22:00',30,'1,2,3,4,5',1,'[{\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S01\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S02\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"DELTA\", \"stationCode\": \"S05\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S06\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S09\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S10\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"DELTA\", \"stationCode\": \"S13\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S14\", \"targetValue\": 24}, {\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S17\", \"targetValue\": 20}, {\"direction\": \"SUPPLY\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S18\", \"targetValue\": 20}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"DELTA\", \"stationCode\": \"S21\", \"targetValue\": 8}, {\"direction\": \"DEMAND\", \"rationale\": \"自习区和晚餐站出发，宿舍站需保留还车空间\", \"targetMode\": \"ABSOLUTE\", \"stationCode\": \"S22\", \"targetValue\": 24}]','2026-12-26 18:28:47');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dispatch_plan` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `source` varchar(16) NOT NULL,
  `state` varchar(16) NOT NULL,
  `total_bikes` int NOT NULL DEFAULT '0',
  `delivered_bikes` int NOT NULL DEFAULT '0',
  `total_distance_m` bigint NOT NULL DEFAULT '0',
  `sim_at` datetime NOT NULL,
  `finish_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=53 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `dispatch_plan` (`id`, `source`, `state`, `total_bikes`, `delivered_bikes`, `total_distance_m`, `sim_at`, `finish_at`, `created_at`) VALUES (52,'MANUAL','COMPLETED',42,42,1628,'2026-12-21 07:30:00','2026-12-21 07:40:00','2026-12-27 13:14:15');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dispatch_task` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `source` varchar(16) NOT NULL,
  `task_type` varchar(16) NOT NULL,
  `station_id` bigint NOT NULL,
  `event_id` bigint DEFAULT NULL,
  `priority` int NOT NULL DEFAULT '3',
  `urgency` varchar(16) NOT NULL DEFAULT 'NORMAL',
  `quantity` int NOT NULL,
  `delivered` int NOT NULL DEFAULT '0',
  `state` varchar(16) NOT NULL DEFAULT 'WAITING',
  `deadline` datetime DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  `sim_at` datetime NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=162 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `dispatch_task` (`id`, `source`, `task_type`, `station_id`, `event_id`, `priority`, `urgency`, `quantity`, `delivered`, `state`, `deadline`, `note`, `sim_at`, `created_at`, `updated_at`) VALUES (159,'EVENT','PRE_DISPATCH',2,1,3,'NORMAL',24,14,'WAITING','2026-12-21 08:00:00','作息事件「上课」提前补车','2026-12-21 07:29:00','2026-12-27 13:13:35','2026-12-27 13:38:15');
INSERT INTO `dispatch_task` (`id`, `source`, `task_type`, `station_id`, `event_id`, `priority`, `urgency`, `quantity`, `delivered`, `state`, `deadline`, `note`, `sim_at`, `created_at`, `updated_at`) VALUES (160,'EVENT','PRE_DISPATCH',10,1,3,'NORMAL',24,14,'WAITING','2026-12-21 08:00:00','作息事件「上课」提前补车','2026-12-21 07:29:00','2026-12-27 13:13:35','2026-12-27 13:38:16');
INSERT INTO `dispatch_task` (`id`, `source`, `task_type`, `station_id`, `event_id`, `priority`, `urgency`, `quantity`, `delivered`, `state`, `deadline`, `note`, `sim_at`, `created_at`, `updated_at`) VALUES (161,'EVENT','PRE_DISPATCH',18,1,3,'NORMAL',24,14,'WAITING','2026-12-21 08:00:00','作息事件「上课」提前补车','2026-12-21 07:29:00','2026-12-27 13:13:35','2026-12-27 13:38:15');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dispatch_trip` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `plan_id` bigint NOT NULL,
  `trip_no` int NOT NULL,
  `truck_id` bigint NOT NULL,
  `pickup_station_id` bigint NOT NULL,
  `dropoff_station_id` bigint NOT NULL,
  `quantity` int NOT NULL,
  `distance_m` int NOT NULL,
  `traveled_m` int NOT NULL DEFAULT '0',
  `state` varchar(16) NOT NULL,
  `depart_at` datetime NOT NULL,
  `eta` datetime NOT NULL,
  `finish_at` datetime DEFAULT NULL,
  `route_json` json NOT NULL,
  `stops_json` json NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB AUTO_INCREMENT=146 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `dispatch_trip` (`id`, `plan_id`, `trip_no`, `truck_id`, `pickup_station_id`, `dropoff_station_id`, `quantity`, `distance_m`, `traveled_m`, `state`, `depart_at`, `eta`, `finish_at`, `route_json`, `stops_json`, `created_at`) VALUES (143,52,1,1,1,2,14,711,711,'COMPLETED','2026-12-21 07:30:00','2026-12-21 07:39:51','2026-12-21 07:40:00','{\"loaded\": true, \"nodeIds\": [\"D01\", \"R011\", \"R008\", \"B06\", \"R002\", \"R003\", \"R004\", \"B01\", \"S01\", \"B01\", \"R004\", \"B02\", \"S02\"], \"edgeLengthsM\": [22, 68, 35, 61, 124, 76, 24, 2, 2, 24, 271, 2], \"loadFinishAt\": \"2026-12-20T23:35:09Z\", \"pickupArriveAt\": \"2026-12-20T23:31:39Z\", \"pickupNodeIndex\": 8, \"deadheadDistanceM\": 412, \"routeStationNames\": [\"文园西\", \"文园东\"]}','[{\"nodeId\": \"S02\", \"stopNo\": 1, \"taskId\": 159, \"arriveAt\": \"2026-12-20T23:36:21Z\", \"finishAt\": \"2026-12-20T23:39:51Z\", \"quantity\": 14, \"unloaded\": true, \"stationId\": 2, \"stationCode\": \"S02\", \"stationName\": \"文园东\", \"cumulativeDistanceM\": 711}]','2026-12-27 13:14:14');
INSERT INTO `dispatch_trip` (`id`, `plan_id`, `trip_no`, `truck_id`, `pickup_station_id`, `dropoff_station_id`, `quantity`, `distance_m`, `traveled_m`, `state`, `depart_at`, `eta`, `finish_at`, `route_json`, `stops_json`, `created_at`) VALUES (144,52,2,2,9,10,14,359,359,'COMPLETED','2026-12-21 07:30:00','2026-12-21 07:38:27','2026-12-21 07:39:00','{\"loaded\": true, \"nodeIds\": [\"D02\", \"R043\", \"B09\", \"S09\", \"B09\", \"R043\", \"D02\", \"R046\", \"R052\", \"B10\", \"S10\"], \"edgeLengthsM\": [43, 38, 2, 2, 38, 43, 52, 78, 61, 2], \"loadFinishAt\": \"2026-12-20T23:33:50Z\", \"pickupArriveAt\": \"2026-12-20T23:30:20Z\", \"pickupNodeIndex\": 3, \"deadheadDistanceM\": 83, \"routeStationNames\": [\"沁园西\", \"沁园东\"]}','[{\"nodeId\": \"S10\", \"stopNo\": 1, \"taskId\": 160, \"arriveAt\": \"2026-12-20T23:34:57Z\", \"finishAt\": \"2026-12-20T23:38:27Z\", \"quantity\": 14, \"unloaded\": true, \"stationId\": 10, \"stationCode\": \"S10\", \"stationName\": \"沁园东\", \"cumulativeDistanceM\": 359}]','2026-12-27 13:14:14');
INSERT INTO `dispatch_trip` (`id`, `plan_id`, `trip_no`, `truck_id`, `pickup_station_id`, `dropoff_station_id`, `quantity`, `distance_m`, `traveled_m`, `state`, `depart_at`, `eta`, `finish_at`, `route_json`, `stops_json`, `created_at`) VALUES (145,52,3,3,17,18,14,558,558,'COMPLETED','2026-12-21 07:30:00','2026-12-21 07:39:15','2026-12-21 07:40:00','{\"loaded\": true, \"nodeIds\": [\"D03\", \"R081\", \"R082\", \"B17\", \"S17\", \"B17\", \"R082\", \"R081\", \"D03\", \"B18\", \"S18\"], \"edgeLengthsM\": [129, 72, 59, 2, 2, 59, 72, 129, 32, 2], \"loadFinishAt\": \"2026-12-20T23:34:33Z\", \"pickupArriveAt\": \"2026-12-20T23:31:03Z\", \"pickupNodeIndex\": 4, \"deadheadDistanceM\": 262, \"routeStationNames\": [\"晖园\", \"硕园\"]}','[{\"nodeId\": \"S18\", \"stopNo\": 1, \"taskId\": 161, \"arriveAt\": \"2026-12-20T23:35:45Z\", \"finishAt\": \"2026-12-20T23:39:15Z\", \"quantity\": 14, \"unloaded\": true, \"stationId\": 18, \"stationCode\": \"S18\", \"stationName\": \"硕园\", \"cumulativeDistanceM\": 558}]','2026-12-27 13:14:14');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `dispatch_truck` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(16) NOT NULL,
  `area` varchar(16) NOT NULL,
  `depot_code` varchar(16) NOT NULL,
  `capacity` int NOT NULL DEFAULT '20',
  `enabled` tinyint(1) NOT NULL DEFAULT '1',
  `state` varchar(16) NOT NULL DEFAULT 'IDLE',
  `node_code` varchar(16) NOT NULL,
  `cargo` int NOT NULL DEFAULT '0',
  `available_at` datetime NOT NULL,
  `active_trip_id` bigint DEFAULT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`)
) ENGINE=InnoDB AUTO_INCREMENT=4 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `dispatch_truck` (`id`, `code`, `area`, `depot_code`, `capacity`, `enabled`, `state`, `node_code`, `cargo`, `available_at`, `active_trip_id`, `updated_at`) VALUES (1,'T01','WEST','D01',20,1,'IDLE','S02',0,'2026-12-21 07:40:00',NULL,'2026-12-27 13:38:15');
INSERT INTO `dispatch_truck` (`id`, `code`, `area`, `depot_code`, `capacity`, `enabled`, `state`, `node_code`, `cargo`, `available_at`, `active_trip_id`, `updated_at`) VALUES (2,'T02','CENTRAL','D02',20,1,'IDLE','S10',0,'2026-12-21 07:39:00',NULL,'2026-12-27 13:38:16');
INSERT INTO `dispatch_truck` (`id`, `code`, `area`, `depot_code`, `capacity`, `enabled`, `state`, `node_code`, `cargo`, `available_at`, `active_trip_id`, `updated_at`) VALUES (3,'T03','EAST','D03',20,1,'IDLE','S18',0,'2026-12-21 07:40:00',NULL,'2026-12-27 13:38:15');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `ride_record` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `from_station_id` bigint NOT NULL,
  `to_station_id` bigint NOT NULL,
  `quantity` int NOT NULL,
  `sim_at` datetime NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_ride_sim_from` (`from_station_id`,`sim_at`),
  KEY `idx_ride_sim_to` (`to_station_id`,`sim_at`)
) ENGINE=InnoDB AUTO_INCREMENT=2290 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2245,1,12,1,'2026-12-21 07:40:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2246,10,20,1,'2026-12-21 07:40:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2247,18,4,1,'2026-12-21 07:40:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2248,2,3,1,'2026-12-21 07:41:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2249,10,11,1,'2026-12-21 07:41:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2250,18,19,1,'2026-12-21 07:41:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2287,2,3,1,'2026-12-21 07:42:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2288,10,11,1,'2026-12-21 07:42:00');
INSERT INTO `ride_record` (`id`, `from_station_id`, `to_station_id`, `quantity`, `sim_at`) VALUES (2289,17,19,1,'2026-12-21 07:42:00');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `simulation_state` (
  `id` bigint NOT NULL,
  `scenario_version` varchar(64) NOT NULL,
  `seed` bigint NOT NULL,
  `clock` varchar(16) NOT NULL DEFAULT 'PAUSED',
  `mode` varchar(16) NOT NULL DEFAULT 'MANUAL',
  `sim_at` datetime NOT NULL,
  `start_at` datetime NOT NULL,
  `speed` int NOT NULL DEFAULT '30',
  `cursor_no` bigint NOT NULL DEFAULT '0',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `simulation_state` (`id`, `scenario_version`, `seed`, `clock`, `mode`, `sim_at`, `start_at`, `speed`, `cursor_no`, `updated_at`) VALUES (1,'nuist-pukou-v1',20261219,'PAUSED','MANUAL','2026-12-21 07:42:00','2026-12-21 07:29:00',30,13,'2026-12-26 18:28:47');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `station` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `code` varchar(16) NOT NULL,
  `name` varchar(64) NOT NULL,
  `area` varchar(16) NOT NULL,
  `node_code` varchar(16) NOT NULL,
  `capacity` int NOT NULL,
  `base_target` int NOT NULL,
  `urgent_pct` int NOT NULL DEFAULT '10',
  `trigger_pct` int NOT NULL DEFAULT '20',
  `clear_pct` int NOT NULL DEFAULT '40',
  `initial_bikes` int NOT NULL,
  `on_hand` int NOT NULL,
  `reserved_out` int NOT NULL DEFAULT '0',
  `reserved_in` int NOT NULL DEFAULT '0',
  `alert_open` tinyint(1) NOT NULL DEFAULT '0',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `code` (`code`)
) ENGINE=InnoDB AUTO_INCREMENT=25 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (1,'S01','文园西','WEST','S01',60,24,10,20,40,44,29,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (2,'S02','文园东','WEST','S02',60,24,10,20,40,16,28,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (3,'S03','滨江楼','WEST','S03',60,24,10,20,40,30,32,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (4,'S04','揽江楼','WEST','S04',60,24,10,20,40,30,31,0,0,0,'2026-12-27 13:38:15');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (5,'S05','阅江楼自习区','WEST','S05',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (6,'S06','西苑食堂','WEST','S06',60,24,10,20,40,30,30,0,0,0,'2026-12-27 13:38:00');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (7,'S07','西苑运动场','WEST','S07',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (8,'S08','西苑南门','WEST','S08',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (9,'S09','沁园西','CENTRAL','S09',60,24,10,20,40,44,30,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (10,'S10','沁园东','CENTRAL','S10',60,24,10,20,40,16,27,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (11,'S11','明德楼','CENTRAL','S11',60,24,10,20,40,30,32,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (12,'S12','尚贤楼','CENTRAL','S12',60,24,10,20,40,30,31,0,0,0,'2026-12-27 13:38:15');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (13,'S13','图书馆','CENTRAL','S13',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (14,'S14','中苑食堂','CENTRAL','S14',60,24,10,20,40,30,30,0,0,0,'2026-12-27 13:38:00');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (15,'S15','中苑运动场','CENTRAL','S15',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (16,'S16','风云剧场','CENTRAL','S16',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (17,'S17','晖园','EAST','S17',60,24,10,20,40,44,29,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (18,'S18','硕园','EAST','S18',60,24,10,20,40,16,28,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (19,'S19','文德楼','EAST','S19',60,24,10,20,40,30,32,0,0,0,'2026-12-27 13:38:29');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (20,'S20','气象楼','EAST','S20',60,24,10,20,40,30,31,0,0,0,'2026-12-27 13:38:15');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (21,'S21','东苑自习区','EAST','S21',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (22,'S22','东苑食堂','EAST','S22',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (23,'S23','体育馆','EAST','S23',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
INSERT INTO `station` (`id`, `code`, `name`, `area`, `node_code`, `capacity`, `base_target`, `urgent_pct`, `trigger_pct`, `clear_pct`, `initial_bikes`, `on_hand`, `reserved_out`, `reserved_in`, `alert_open`, `updated_at`) VALUES (24,'S24','东苑东门','EAST','S24',60,24,10,20,40,30,30,0,0,0,'2026-12-26 18:28:47');
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `sys_admin` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `username` varchar(64) NOT NULL,
  `password_hash` varchar(128) NOT NULL,
  `role` varchar(32) NOT NULL DEFAULT 'ADMIN',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `username` (`username`)
) ENGINE=InnoDB AUTO_INCREMENT=2 DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
INSERT INTO `sys_admin` (`id`, `username`, `password_hash`, `role`, `created_at`) VALUES (1,'admin','28ea4a7e0ef48d558acaaf073a0d4753470758ed59ebd0ebf0c0a3e95a3d6bc3','ADMIN','2026-12-27 20:44:16');
SET SESSION time_zone = @previous_time_zone;
