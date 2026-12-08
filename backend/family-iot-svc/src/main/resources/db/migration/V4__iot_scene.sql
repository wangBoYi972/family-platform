-- 场景：借鉴 Home Assistant scene，把一组设备的当前状态存成快照，激活时重放命令。
-- 传感器不进快照。场景按家庭隔离，名称在家庭内唯一。
CREATE TABLE IF NOT EXISTS iot_scene (
  id BIGINT AUTO_INCREMENT PRIMARY KEY,
  household_id BIGINT NOT NULL,
  scene_id VARCHAR(64) NOT NULL,
  name VARCHAR(32) NOT NULL,
  snapshot JSON NOT NULL,
  created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
  updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  UNIQUE KEY uk_household_scene (household_id, scene_id),
  UNIQUE KEY uk_household_scene_name (household_id, name),
  KEY idx_household (household_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
