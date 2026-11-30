-- 去中枢化：家居改为红外遥控直控，设备由用户自己录入并保存，不再绑定 Home Assistant 中枢。
DROP TABLE IF EXISTS iot_hub;

-- 设备来源语义从 HUB/MANUAL 统一为 IR（用户自录红外设备）。
UPDATE iot_device_snapshot SET device_source = 'IR' WHERE device_source <> 'IR';
ALTER TABLE iot_device_snapshot
    MODIFY COLUMN device_source VARCHAR(16) NOT NULL DEFAULT 'IR' COMMENT '设备来源: IR=用户自录红外设备';
