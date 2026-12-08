(function () {
  "use strict";

  function esc(value) {
    return String(value).replace(/[&<>"']/g, function (ch) {
      return { "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[ch];
    });
  }
  function yuan(cents) {
    var sign = cents < 0 ? "-" : "";
    var abs = Math.abs(cents);
    return sign + (abs / 100).toFixed(2);
  }
  function q(sel, root) { return (root || document).querySelector(sel); }
  function qa(sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); }

  /* ---------- 目录 ---------- */
  var toggle = q(".nav-toggle");
  var nav = q(".site-nav");
  function setOpen(open) {
    if (!nav || !toggle) return;
    nav.classList.toggle("open", open);
    toggle.setAttribute("aria-expanded", open ? "true" : "false");
  }
  if (toggle && nav) {
    toggle.addEventListener("click", function () { setOpen(!nav.classList.contains("open")); });
    nav.addEventListener("click", function (event) {
      if (event.target.closest("a")) setOpen(false);
    });
    document.addEventListener("keydown", function (event) {
      if (event.key === "Escape") setOpen(false);
    });
    document.addEventListener("click", function (event) {
      if (!event.target.closest(".site-header")) setOpen(false);
    });
    var links = qa("a[href^='#']", nav);
    var sections = links.map(function (link) { return document.querySelector(link.getAttribute("href")); }).filter(Boolean);
    if ("IntersectionObserver" in window && sections.length) {
      var visible = new Set();
      var observer = new IntersectionObserver(function (entries) {
        entries.forEach(function (entry) {
          if (entry.isIntersecting) visible.add(entry.target.id);
          else visible.delete(entry.target.id);
        });
        var current = sections.find(function (section) { return visible.has(section.id); });
        links.forEach(function (link) {
          var on = current && link.getAttribute("href") === "#" + current.id;
          if (on) link.setAttribute("aria-current", "true");
          else link.removeAttribute("aria-current");
        });
      }, { rootMargin: "-40% 0px -45% 0px", threshold: 0.01 });
      sections.forEach(function (section) { observer.observe(section); });
    }
  }

  function bindSwitch(buttons, onSelect) {
    buttons.forEach(function (button, index) {
      button.addEventListener("click", function () { onSelect(button); });
      if (button.getAttribute("role") !== "tab") return;
      button.addEventListener("keydown", function (event) {
        var key = event.key;
        var next = null;
        if (key === "ArrowRight" || key === "ArrowDown") next = buttons[(index + 1) % buttons.length];
        else if (key === "ArrowLeft" || key === "ArrowUp") next = buttons[(index - 1 + buttons.length) % buttons.length];
        else if (key === "Home") next = buttons[0];
        else if (key === "End") next = buttons[buttons.length - 1];
        if (!next || next === button) return;
        event.preventDefault();
        onSelect(next);
        next.focus();
      });
    });
  }

  /* ---------- 首屏预览 ---------- */
  var stage = q("[data-stage]");
  if (stage) {
    bindSwitch(qa("[data-view-btn]", stage), function (button) {
      var view = button.getAttribute("data-view-btn");
      qa("[data-view-btn]", stage).forEach(function (item) {
        var on = item === button;
        item.setAttribute("aria-selected", on ? "true" : "false");
        item.tabIndex = on ? 0 : -1;
      });
      qa("[data-view]", stage).forEach(function (panel) {
        panel.hidden = panel.getAttribute("data-view") !== view;
      });
    });
    qa("[data-sub]", stage).forEach(function (group) {
      bindSwitch(qa("[data-sub-btn]", group), function (button) {
        var name = button.getAttribute("data-sub-btn");
        qa("[data-sub-btn]", group).forEach(function (item) {
          item.setAttribute("aria-pressed", item === button ? "true" : "false");
        });
        qa("[data-sub-pane]", group).forEach(function (pane) {
          pane.hidden = pane.getAttribute("data-sub-pane") !== name;
        });
      });
    });
  }

  /* ---------- 场景切换 ---------- */
  var showcase = q("[data-showcase]");
  if (showcase) {
    bindSwitch(qa("[data-feature]", showcase), function (button) {
      var name = button.getAttribute("data-feature");
      qa("[data-feature]", showcase).forEach(function (item) {
        var on = item === button;
        item.setAttribute("aria-selected", on ? "true" : "false");
        item.tabIndex = on ? 0 : -1;
      });
      qa("[data-feature-panel]", showcase).forEach(function (panel) {
        panel.hidden = panel.getAttribute("data-feature-panel") !== name;
      });
    });
  }

  /* ---------- 家居演示 ---------- */
  var iotRoot = q("[data-iot]");
  if (iotRoot) {
    var devices = [
      { id: "ir.light.living01", name: "客厅主灯", brand: "飞利浦", area: "客厅", type: "light", on: true, brightness: 80 },
      { id: "ir.climate.living01", name: "客厅空调", brand: "格力", area: "客厅", type: "climate", on: true, temp: 26, mode: "cool", fan: "auto" },
      { id: "ir.media.living01", name: "客厅电视", brand: "索尼", area: "客厅", type: "media_player", on: false, volume: 30, muted: false, channel: "HDMI 1", paused: false },
      { id: "ir.sensor.living01", name: "客厅温度", brand: "传感器", area: "客厅", type: "sensor", value: "24.5°C" },
      { id: "ir.switch.bed01", name: "加湿器", brand: "智能插座", area: "主卧", type: "switch", on: true }
    ];
    var view = "list";
    var selectedId = null;
    var seq = 2;
    var iotLog = "示例数据只在这个页面里改。产品里的命令更新本家庭快照并写命令日志，不连接中枢。";
    var addForm = { name: "书房台灯", type: "light", brand: "", area: "" };
    var irPhase = "idle";
    var scenes = [];
    var sceneName = "";
    var sceneSeq = 0;
    var modes = ["cool", "heat", "dry", "fan_only", "auto", "off"];
    var modeLabel = { cool: "制冷", heat: "制热", dry: "除湿", fan_only: "送风", auto: "自动", off: "关闭", low: "低速", mid: "中速", high: "高速" };
    var fans = ["auto", "low", "mid", "high"];
    var typeLabel = { light: "灯", switch: "插座 / 开关", climate: "空调", media_player: "电视 / 音响", sensor: "传感器" };
    var icons = { light: "💡", switch: "🔌", climate: "❄️", media_player: "📺", sensor: "📊" };
    function findDevice(id) { return devices.find(function (item) { return item.id === id; }); }
    function summary(item) {
      if (item.type === "sensor") return item.value;
      if (item.type === "climate") return (item.on ? modeLabel[item.mode] : "关闭") + " " + item.temp + "°C";
      if (item.type === "media_player") {
        var play = item.paused ? "已暂停" : (item.on ? "播放中" : "已关闭");
        return play + " · " + item.channel + " · " + item.volume + "%";
      }
      if (item.type === "light" && item.on) return "已开启 · 亮度 " + item.brightness + "%";
      return item.on ? "已开启" : "已关闭";
    }
    function readAddForm() {
      var name = q("[data-add-name]", iotRoot);
      var type = q("[data-add-type]", iotRoot);
      var brand = q("[data-add-brand]", iotRoot);
      var area = q("[data-add-area]", iotRoot);
      if (name) addForm.name = name.value;
      if (type) addForm.type = type.value;
      if (brand) addForm.brand = brand.value;
      if (area) addForm.area = area.value;
    }
    function renderIot() {
      var html = '<p class="demo-flag">示例界面 · 演示数据 · 红外直控</p>';
      if (view === "add") {
        html += '<div class="check-row"><strong>添加设备</strong><button type="button" class="mini-btn" data-back>返回列表</button></div>';
        html += '<p class="demo-note">录入要用红外遥控的家电。确认看到物理响应后才能加入。这一步在示例里只改按钮状态。</p>';
        html += '<form class="iot-form" data-iot-form>';
        html += '<label>设备名称<input data-add-name maxlength="64" value="' + esc(addForm.name) + '" /></label>';
        html += '<label>设备类型<select data-add-type>';
        ["light", "switch", "climate", "media_player", "sensor"].forEach(function (type) {
          html += '<option value="' + type + '"' + (addForm.type === type ? " selected" : "") + ">" + typeLabel[type] + "</option>";
        });
        html += "</select></label>";
        html += '<label>品牌（选填）<input data-add-brand maxlength="64" value="' + esc(addForm.brand) + '" placeholder="如：格力" /></label>';
        html += '<label>所在区域（选填）<input data-add-area maxlength="32" value="' + esc(addForm.area) + '" placeholder="如：客厅" /></label>';
        html += "</form>";
        html += '<div class="scene-row"><button type="button" class="mini-btn" data-ir-start' + (irPhase === "passed" ? " disabled" : "") + ">开始红外验证</button>";
        if (irPhase === "await") {
          html += '<button type="button" class="mini-btn" data-ir-no>没反应，重试</button>';
          html += '<button type="button" class="mini-btn" data-ir-yes>有响应，验证通过</button>';
        }
        var ready = irPhase === "passed" && addForm.name.trim();
        html += '<button type="button" class="mini-btn" data-ir-save' + (ready ? "" : " disabled") + ">加入家庭</button></div>";
      } else if (view === "detail") {
        var item = findDevice(selectedId);
        if (!item) { view = "list"; selectedId = null; }
        else {
          html += '<div class="check-row"><strong>设备明细</strong><button type="button" class="mini-btn" data-back>返回列表</button></div>';
          html += '<p class="demo-note">' + icons[item.type] + " " + esc(item.name) + " · " + esc(item.brand || typeLabel[item.type]) + " · " + esc(item.area) + " · IR</p>";
          html += '<p class="demo-note">' + esc(item.id) + "</p>";
          if (item.type === "sensor") {
            html += '<p class="sensor">' + esc(item.value) + "</p>";
            html += '<p class="demo-note">传感器只读，没有开关命令。</p>';
          } else if (item.type === "climate") {
            html += '<div class="check-row"><span>' + summary(item) + '</span><button type="button" class="switch-pill" data-iot-toggle="' + esc(item.id) + '" aria-pressed="' + (item.on ? "true" : "false") + '" aria-label="开关空调"><span class="knob"></span></button></div>';
            html += '<div class="check-row"><span>目标温度 ' + item.temp + "°C（16–35）</span><span>";
            html += '<button type="button" class="mini-btn" data-temp="-1">−</button> <button type="button" class="mini-btn" data-temp="1">＋</button></span></div>';
            html += '<div class="pills">';
            modes.forEach(function (mode) {
              html += '<button type="button" class="chip" data-mode="' + mode + '" aria-pressed="' + (item.mode === mode ? "true" : "false") + '">' + modeLabel[mode] + "</button>";
            });
            html += "</div><div class=\"pills\">";
            fans.forEach(function (fan) {
              html += '<button type="button" class="chip" data-fan="' + fan + '" aria-pressed="' + (item.fan === fan ? "true" : "false") + '">' + modeLabel[fan] + "</button>";
            });
            html += "</div>";
          } else if (item.type === "media_player") {
            html += '<div class="check-row"><span>' + summary(item) + '</span><button type="button" class="switch-pill" data-iot-toggle="' + esc(item.id) + '" aria-pressed="' + (item.on ? "true" : "false") + '" aria-label="开关电视"><span class="knob"></span></button></div>';
            html += '<div class="check-row"><span>音量 ' + item.volume + "%</span><span>";
            html += '<button type="button" class="mini-btn" data-vol="-10">−</button> <button type="button" class="mini-btn" data-vol="10">＋</button></span></div>';
            html += '<div class="scene-row"><button type="button" class="mini-btn" data-mute>' + (item.muted ? "取消静音" : "静音") + "</button>";
            html += '<button type="button" class="mini-btn" data-media="prev">上一曲</button>';
            html += '<button type="button" class="mini-btn" data-media="toggle">' + (item.paused ? "播放" : "暂停") + "</button>";
            html += '<button type="button" class="mini-btn" data-media="next">下一曲</button></div>';
            html += '<div class="scene-row">';
            ["HDMI 1", "HDMI 2", "TV"].forEach(function (channel) {
              html += '<button type="button" class="chip" data-channel="' + esc(channel) + '" aria-pressed="' + (item.channel === channel ? "true" : "false") + '">' + esc(channel) + "</button>";
            });
            html += "</div>";
          } else {
            html += '<div class="check-row"><span>' + summary(item) + '</span><button type="button" class="switch-pill" data-iot-toggle="' + esc(item.id) + '" aria-pressed="' + (item.on ? "true" : "false") + '" aria-label="开关"><span class="knob"></span></button></div>';
            if (item.type === "light" && item.on) {
              html += '<div class="check-row"><span>亮度 ' + item.brightness + '%</span><span>';
              html += '<button type="button" class="mini-btn" data-bright="-10">−</button> <button type="button" class="mini-btn" data-bright="10">＋</button></span></div>';
            }
          }
          html += '<div class="scene-row"><button type="button" class="mini-btn" data-test>检测连接状态</button></div>';
          html += '<p class="demo-note">探测结果是本地说明。产品里 realHardware 固定为 false，服务不向硬件发请求。</p>';
        }
      }
      if (view === "list") {
        html += '<div class="scene-row"><span class="chip">红外控制</span><button type="button" class="mini-btn" data-add>＋ 添加设备</button></div>';
        html += '<div class="scene-row"><span class="chip">场景</span>';
        scenes.forEach(function (scene) {
          html += '<button type="button" class="mini-btn" data-scene="' + esc(scene.id) + '">🎬 ' + esc(scene.name) + "</button>";
          html += '<button type="button" class="mini-btn" data-scene-del="' + esc(scene.id) + '" aria-label="删除' + esc(scene.name) + '">×</button>';
        });
        html += '<input data-scene-name maxlength="32" placeholder="如：观影" value="' + esc(sceneName) + '" />';
        html += '<button type="button" class="mini-btn" data-scene-save>保存当前状态</button></div>';
        if (!scenes.length) html += '<p class="demo-note">场景记下灯、插座、空调和电视的当前状态，再按这个状态重放指令。传感器不包含在内。</p>';
        var areas = [];
        devices.forEach(function (item) {
          var bucket = areas.find(function (area) { return area.name === item.area; });
          if (!bucket) { bucket = { name: item.area, items: [] }; areas.push(bucket); }
          bucket.items.push(item);
        });
        if (!areas.length) html += '<p class="demo-note">还没有设备。点「添加设备」录入一台红外家电。产品不会预置 demo 设备。</p>';
        areas.forEach(function (area) {
          html += '<p class="area-label"><span>' + esc(area.name) + "</span><span>" + area.items.length + " 台</span></p>";
          html += '<div class="device-grid">';
          area.items.forEach(function (item) {
            html += '<button type="button" class="device-card' + (item.on ? " on" : "") + '" data-open="' + esc(item.id) + '">';
            html += '<span><span class="name">' + icons[item.type] + " " + esc(item.name) + '</span><span class="sub">' + esc(item.brand || typeLabel[item.type]) + " · " + esc(summary(item)) + "</span></span>";
            html += "</button>";
          });
          html += "</div>";
        });
      }
      html += '<p class="log-line" role="status">' + esc(iotLog) + "</p>";
      iotRoot.innerHTML = html;
    }
    iotRoot.addEventListener("submit", function (event) {
      if (event.target.closest("[data-iot-form]")) event.preventDefault();
    });
    iotRoot.addEventListener("click", function (event) {
      if (view === "add") readAddForm();
      var sceneInput = q("[data-scene-name]", iotRoot);
      if (sceneInput) sceneName = sceneInput.value;
      var open = event.target.closest("[data-open]");
      var back = event.target.closest("[data-back]");
      var toggleBtn = event.target.closest("[data-iot-toggle]");
      var tempBtn = event.target.closest("[data-temp]");
      var modeBtn = event.target.closest("[data-mode]");
      var fanBtn = event.target.closest("[data-fan]");
      var volBtn = event.target.closest("[data-vol]");
      var muteBtn = event.target.closest("[data-mute]");
      var channelBtn = event.target.closest("[data-channel]");
      var mediaBtn = event.target.closest("[data-media]");
      var brightBtn = event.target.closest("[data-bright]");
      var testBtn = event.target.closest("[data-test]");
      var addBtn = event.target.closest("[data-add]");
      var irStart = event.target.closest("[data-ir-start]");
      var irYes = event.target.closest("[data-ir-yes]");
      var irNo = event.target.closest("[data-ir-no]");
      var irSave = event.target.closest("[data-ir-save]");
      var sceneSave = event.target.closest("[data-scene-save]");
      var sceneDel = event.target.closest("[data-scene-del]");
      var sceneBtn = event.target.closest("[data-scene]");
      var changed = false;
      if (open) { selectedId = open.getAttribute("data-open"); view = "detail"; changed = true; }
      if (back) { view = "list"; selectedId = null; changed = true; }
      if (addBtn) { view = "add"; irPhase = "idle"; changed = true; iotLog = "先填写名称，再确认红外响应。服务端不接收这次确认。"; }
      if (toggleBtn) {
        var found = findDevice(toggleBtn.getAttribute("data-iot-toggle"));
        if (found && found.type !== "sensor") {
          found.on = !found.on;
          if (found.type === "climate") {
            found.mode = found.on ? (found.mode === "off" ? "cool" : found.mode) : "off";
          }
          if (found.type === "media_player" && !found.on) found.paused = false;
          iotLog = found.type + "." + (found.on ? "turn_on" : "turn_off") + " · " + found.name;
          changed = true;
        }
      }
      if (tempBtn) {
        var ac = findDevice(selectedId);
        var next = ac.temp + Number(tempBtn.getAttribute("data-temp"));
        if (next < 16 || next > 35) iotLog = "climate.set_temperature 被拒绝：温度必须在 16–35，接口返回 400。";
        else { ac.temp = next; ac.on = true; if (ac.mode === "off") ac.mode = "cool"; iotLog = "climate.set_temperature · " + next + "°C"; }
        changed = true;
      }
      if (modeBtn) {
        var climate = findDevice(selectedId);
        climate.mode = modeBtn.getAttribute("data-mode");
        climate.on = climate.mode !== "off";
        iotLog = "climate.set_hvac_mode · " + climate.mode;
        changed = true;
      }
      if (fanBtn) {
        findDevice(selectedId).fan = fanBtn.getAttribute("data-fan");
        iotLog = "climate.set_fan_mode · " + fanBtn.getAttribute("data-fan");
        changed = true;
      }
      if (volBtn) {
        var tv = findDevice(selectedId);
        var level = Math.max(0, Math.min(100, tv.volume + Number(volBtn.getAttribute("data-vol"))));
        tv.volume = level;
        iotLog = "media_player.volume_set · " + (level / 100).toFixed(2);
        changed = true;
      }
      if (muteBtn) {
        var player = findDevice(selectedId);
        player.muted = !player.muted;
        iotLog = "media_player.volume_mute · " + player.muted;
        changed = true;
      }
      if (channelBtn) {
        findDevice(selectedId).channel = channelBtn.getAttribute("data-channel");
        iotLog = "media_player.select_source · " + channelBtn.getAttribute("data-channel");
        changed = true;
      }
      if (mediaBtn) {
        var media = findDevice(selectedId);
        var action = mediaBtn.getAttribute("data-media");
        if (action === "toggle") {
          media.paused = !media.paused;
          media.on = true;
          iotLog = media.paused ? "media_player.media_pause" : "media_player.media_play";
        } else {
          media.on = true;
          iotLog = action === "next" ? "media_player.media_next_track" : "media_player.media_previous_track";
        }
        changed = true;
      }
      if (brightBtn) {
        var lamp = findDevice(selectedId);
        lamp.brightness = Math.max(0, Math.min(100, lamp.brightness + Number(brightBtn.getAttribute("data-bright"))));
        lamp.on = true;
        iotLog = "light.turn_on · brightness " + Math.round(lamp.brightness / 100 * 255);
        changed = true;
      }
      if (testBtn) {
        var target = findDevice(selectedId);
        iotLog = "「" + target.name + "」连接正常；开关/调控指令经平台下发，由家庭侧红外发射器执行。本页是示例，realHardware=false。";
        changed = true;
      }
      if (irStart) {
        if (!addForm.name.trim()) iotLog = "设备名称不能为空。";
        else { irPhase = "await"; iotLog = "请用遥控器对准设备操作一次，然后确认是否有响应。服务端看不到这一步。"; }
        changed = true;
      }
      if (irYes) { irPhase = "passed"; iotLog = "已确认物理响应。「加入家庭」可以点。请求体仍然只有名称、类型、品牌和区域。"; changed = true; }
      if (irNo) { irPhase = "idle"; iotLog = "未确认到响应，「加入家庭」保持不可用。"; changed = true; }
      if (irSave) {
        if (irPhase !== "passed" || !addForm.name.trim()) iotLog = "名称和红外确认都要有，才能加入。";
        else {
          seq += 1;
          var type = addForm.type;
          var id = "ir." + type + ".demo0" + seq;
          var created = { id: id, name: addForm.name.trim(), brand: addForm.brand.trim(), area: addForm.area.trim() || "自定义", type: type, on: false };
          if (type === "light") created.brightness = 40;
          if (type === "climate") { created.temp = 26; created.mode = "off"; created.fan = "auto"; }
          if (type === "media_player") { created.volume = 30; created.muted = false; created.channel = "HDMI 1"; created.paused = false; }
          if (type === "sensor") created.value = "—";
          devices.push(created);
          selectedId = id;
          view = "detail";
          iotLog = "已录入 IR 设备 " + id + "。产品不会预置这台设备，也不会把它同步到中枢。";
        }
        changed = true;
      }
      if (sceneSave) {
        var sceneLabel = sceneName.trim();
        var controllable = devices.filter(function (item) { return item.type !== "sensor"; });
        if (!sceneLabel) iotLog = "场景名称不能为空。";
        else if (scenes.some(function (scene) { return scene.name === sceneLabel; })) iotLog = "已经有同名场景。";
        else if (!controllable.length) iotLog = "当前没有可以记入场景的设备。";
        else {
          sceneSeq += 1;
          scenes.push({
            id: "scene.demo" + sceneSeq,
            name: sceneLabel,
            items: controllable.map(function (item) { return JSON.parse(JSON.stringify(item)); })
          });
          iotLog = "已保存场景「" + sceneLabel + "」。产品里这是 POST /api/iot/scenes，只记可控制设备的当前状态。";
        }
        changed = true;
      }
      if (sceneBtn) {
        var picked = scenes.find(function (scene) { return scene.id === sceneBtn.getAttribute("data-scene"); });
        if (picked) {
          picked.items.forEach(function (snap) {
            var current = findDevice(snap.id);
            if (!current) return;
            ["on", "brightness", "temp", "mode", "fan", "volume", "muted", "channel", "paused"].forEach(function (key) {
              if (snap[key] !== undefined) current[key] = snap[key];
            });
          });
          iotLog = "scene.turn_on · " + picked.name + "。按快照重放各设备命令，传感器不动。";
          changed = true;
        }
      }
      if (sceneDel) {
        var removeId = sceneDel.getAttribute("data-scene-del");
        scenes = scenes.filter(function (scene) { return scene.id !== removeId; });
        iotLog = "已删除场景。";
        changed = true;
      }
      if (changed) renderIot();
    });
    renderIot();
  }

  /* ---------- 账本演示 ---------- */
  var ledgerRoot = q("[data-ledger]");
  if (ledgerRoot) {
    var members = ["林夏", "周宁"];
    var entries = [
      { month: "2026-11", type: "EXPENSE", category: "餐饮", cents: 8600, payer: "林夏", note: "周末晚饭", splits: [["林夏", 4300], ["周宁", 4300]] },
      { month: "2026-11", type: "EXPENSE", category: "日用", cents: 3200, payer: "周宁", note: "纸巾和洗衣液", splits: [["林夏", 1600], ["周宁", 1600]] },
      { month: "2026-11", type: "EXPENSE", category: "住房", cents: 150000, payer: "林夏", note: "本月房租", splits: [["林夏", 75000], ["周宁", 75000]] },
      { month: "2026-11", type: "EXPENSE", category: "交通", cents: 4800, payer: "周宁", note: "周末往返", splits: [["林夏", 2400], ["周宁", 2400]] },
      { month: "2026-11", type: "INCOME", category: "其他", cents: 20000, payer: "林夏", note: "家庭备用金转入", splits: [] },
      { month: "2026-10", type: "EXPENSE", category: "医疗", cents: 4500, payer: "周宁", note: "社区就诊", splits: [["林夏", 2250], ["周宁", 2250]] },
      { month: "2026-10", type: "EXPENSE", category: "教育", cents: 12800, payer: "林夏", note: "课外材料", splits: [["林夏", 6400], ["周宁", 6400]] },
      { month: "2026-10", type: "EXPENSE", category: "餐饮", cents: 6400, payer: "周宁", note: "月中聚餐", splits: [["林夏", 3200], ["周宁", 3200]] },
      { month: "2026-10", type: "EXPENSE", category: "其他", cents: 900, payer: "林夏", note: "打印", splits: [["林夏", 900]] }
    ];
    var categories = ["全部", "餐饮", "日用", "住房", "交通", "医疗", "教育", "其他"];
    var ledgerMonth = "2026-11";
    var ledgerCategory = "全部";
    function summaryOf(month) {
      var nets = {};
      members.forEach(function (name) { nets[name] = { income: 0, paid: 0, share: 0 }; });
      var income = 0;
      var expense = 0;
      entries.forEach(function (entry) {
        if (entry.month !== month) return;
        var payer = nets[entry.payer];
        if (entry.type === "INCOME") {
          income += entry.cents;
          payer.income += entry.cents;
          return;
        }
        expense += entry.cents;
        payer.paid += entry.cents;
        entry.splits.forEach(function (part) { nets[part[0]].share += part[1]; });
      });
      return { income: income, expense: expense, nets: nets };
    }
    function renderLedger() {
      var summary = summaryOf(ledgerMonth);
      var visible = entries.filter(function (entry) {
        return entry.month === ledgerMonth && (ledgerCategory === "全部" || entry.category === ledgerCategory);
      });
      var html = '<p class="demo-flag">示例界面 · 演示数据 · 金额为整数分</p>';
      html += '<div class="pills" role="group" aria-label="演示月份">';
      ["2026-11", "2026-10"].forEach(function (month) {
        html += '<button type="button" data-month="' + month + '" aria-pressed="' + (ledgerMonth === month ? "true" : "false") + '">' + month + "</button>";
      });
      html += '</div><div class="money"><div><span>收入</span><b class="in">¥' + yuan(summary.income) + '</b></div><div><span>支出</span><b class="out">¥' + yuan(summary.expense) + '</b></div></div>';
      members.forEach(function (name) {
        var net = summary.nets[name].income + summary.nets[name].paid - summary.nets[name].share;
        var label = net > 0 ? "该收" : net < 0 ? "该付" : "持平";
        html += '<div class="net-line"><span>' + esc(name) + '</span><strong class="' + (net > 0 ? "pos" : net < 0 ? "neg" : "") + '">' + label + " ¥" + yuan(Math.abs(net)) + "</strong></div>";
      });
      html += '<p class="demo-note">以上净额按整月计算，不随下面的分类筛选变化。正数是该收，负数是该付。</p>';
      html += '<div class="pills" role="group" aria-label="分类">';
      categories.forEach(function (category) {
        html += '<button type="button" class="chip" data-category="' + esc(category) + '" aria-pressed="' + (ledgerCategory === category ? "true" : "false") + '">' + esc(category) + "</button>";
      });
      html += '</div><div class="entry-list" style="margin-top:8px">';
      if (!visible.length) html += '<p class="demo-note">这个月的演示账里没有「' + esc(ledgerCategory) + '」。</p>';
      visible.forEach(function (entry) {
        var splitText = entry.type === "INCOME" ? "收入不分摊" : entry.splits.map(function (part) { return part[0] + " ¥" + yuan(part[1]); }).join(" · ");
        html += '<article class="entry"><strong>' + esc(entry.category) + " · " + (entry.type === "INCOME" ? "收入" : "支出") + '</strong><span class="amt ' + (entry.type === "INCOME" ? "in" : "out") + '">' + (entry.type === "INCOME" ? "+" : "-") + "¥" + yuan(entry.cents) + '</span><span class="meta">' + (entry.type === "INCOME" ? "收款" : "垫付") + "：" + esc(entry.payer) + " · " + esc(entry.note) + '</span><span class="meta">' + esc(splitText) + "</span></article>";
      });
      html += "</div>";
      ledgerRoot.innerHTML = html;
    }
    ledgerRoot.addEventListener("click", function (event) {
      var monthBtn = event.target.closest("[data-month]");
      var categoryBtn = event.target.closest("[data-category]");
      if (monthBtn) ledgerMonth = monthBtn.getAttribute("data-month");
      if (categoryBtn) ledgerCategory = categoryBtn.getAttribute("data-category");
      if (monthBtn || categoryBtn) renderLedger();
    });
    renderLedger();
  }

  /* ---------- 档案演示 ---------- */
  var archiveRoot = q("[data-archive]");
  if (archiveRoot) {
    var archives = [
      { title: "年度体检摘要", visibility: "FAMILY", body: "血压与血糖在参考范围内。演示正文，不是真实病历。" },
      { title: "用药计划 · 维生素", visibility: "PRIVATE", body: "每日早餐后 1 次。药名与剂量均为演示。" }
    ];
    var doseTaken = false;
    var followSeen = false;
    function renderArchive() {
      var html = '<p class="demo-flag">示例界面 · 演示数据 · 正文在库内加密</p>';
      archives.forEach(function (item, index) {
        var mine = item.visibility === "PRIVATE";
        html += '<article class="archive-card"><h4>' + esc(item.title) + "</h4>";
        html += '<p class="lock">' + (mine ? "仅自己可见 · 其他成员与管理员都看不到" : "家庭成员可见") + "</p>";
        html += "<p>" + esc(item.body) + "</p>";
        html += '<div class="check-row"><span>可见范围</span><button type="button" class="mini-btn" data-vis="' + index + '">' + (mine ? "改为家庭可见" : "改为仅自己可见") + "</button></div></article>";
      });
      html += '<article class="archive-card"><h4>今日健康提醒</h4><p>复诊：11 月 28 日 · 社区医院内科（演示）</p>';
      html += '<div class="check-row"><span>' + (doseTaken ? "维生素已标记服用" : "维生素尚未服用") + '</span><button type="button" class="mini-btn" data-dose>' + (doseTaken ? "撤销" : "标记已服用") + "</button></div>";
      html += '<div class="check-row"><span>' + (followSeen ? "今日复诊提醒已读" : "当天会提醒一次复诊") + '</span><button type="button" class="mini-btn" data-follow>' + (followSeen ? "重新打开" : "知道了") + "</button></div></article>";
      html += '<p class="banner" role="status">微信订阅消息模板尚未接入。家庭端和移动端只在当天弹一次本地提醒，不会因此发出订阅消息。</p>';
      archiveRoot.innerHTML = html;
    }
    archiveRoot.addEventListener("click", function (event) {
      var vis = event.target.closest("[data-vis]");
      if (vis) {
        var item = archives[Number(vis.getAttribute("data-vis"))];
        item.visibility = item.visibility === "PRIVATE" ? "FAMILY" : "PRIVATE";
      }
      if (event.target.closest("[data-dose]")) doseTaken = !doseTaken;
      if (event.target.closest("[data-follow]")) followSeen = !followSeen;
      if (vis || event.target.closest("[data-dose]") || event.target.closest("[data-follow]")) renderArchive();
    });
    renderArchive();
  }

  /* ---------- 协同内容 ---------- */
  var contentRoot = q("[data-content]");
  if (contentRoot) {
    var contentTab = "任务";
    var tasks = [
      { title: "周末买米", who: "林夏", state: "待开始" },
      { title: "整理阳台", who: "周宁", state: "进行中" }
    ];
    function renderContent() {
      var html = '<p class="demo-flag">示例界面 · 演示数据</p><div class="pills" role="tablist" aria-label="内容类型">';
      ["任务", "公告", "日历", "动态"].forEach(function (name) {
        html += '<button type="button" data-content-tab="' + name + '" aria-pressed="' + (contentTab === name ? "true" : "false") + '">' + name + "</button>";
      });
      html += "</div>";
      if (contentTab === "任务") {
        tasks.forEach(function (task, index) {
          html += '<article class="task-card"><strong>' + esc(task.title) + '</strong><div class="check-row"><span>' + esc(task.who) + " · " + esc(task.state) + '</span><button type="button" class="mini-btn" data-task="' + index + '">' + (task.state === "已完成" ? "重开" : "完成") + "</button></div></article>";
        });
      } else if (contentTab === "公告") {
        html += '<article class="task-card"><strong>本周家庭会议</strong><p class="meta">周日晚上，只给自家人看。公告按家庭存放。</p></article>';
      } else if (contentTab === "日历") {
        html += '<article class="task-card"><strong>11 月 28 日 · 家庭日</strong><p class="meta">日历与纪念日在同一服务里。当天纪念日登录后会弹一次，同一天不重复。</p></article>';
      } else {
        html += '<article class="task-card"><strong>阳台的晚霞</strong><p class="meta">动态列表顶部的「＋」进入独立发布页。标题和正文必填，最多 9 张图，可见范围固定为家庭。时光轴可以导出单文件 HTML 纪念册。</p></article>';
      }
      contentRoot.innerHTML = html;
    }
    contentRoot.addEventListener("click", function (event) {
      var tab = event.target.closest("[data-content-tab]");
      var taskBtn = event.target.closest("[data-task]");
      if (tab) contentTab = tab.getAttribute("data-content-tab");
      if (taskBtn) {
        var task = tasks[Number(taskBtn.getAttribute("data-task"))];
        task.state = task.state === "已完成" ? "待开始" : "已完成";
      }
      if (tab || taskBtn) renderContent();
    });
    renderContent();
  }

  /* ---------- 消息与通话 ---------- */
  var imRoot = q("[data-im]");
  if (imRoot) {
    var messages = [
      { who: "周宁", mine: false, text: "晚饭想吃汤面。" },
      { who: "我", mine: true, text: "好，我来煮。", recalled: false }
    ];
    var callState = "idle";
    var recording = false;
    function renderIm() {
      var html = '<p class="demo-flag">示例界面 · 演示数据 · 不会连接服务器</p>';
      if (callState !== "idle") {
        html += '<div class="call-bar" role="status"><span>' + (callState === "ring" ? "周宁 来电 · 信令在 family-media-svc" : "通话中 · 音视频走 WebRTC") + "</span>";
        html += '<span>' + (recording ? "● 录音中（演示）" : "未录音") + "</span></div>";
      }
      html += '<div class="chat">';
      messages.forEach(function (message) {
        html += '<div class="bubble' + (message.mine ? " mine" : "") + '"><span class="who">' + esc(message.who) + "</span>" + esc(message.recalled ? "此消息已撤回" : message.text) + "</div>";
      });
      html += '</div><form class="composer" data-composer><input name="text" maxlength="80" aria-label="演示消息" placeholder="写一句演示消息" /><button class="button" type="submit">发送</button></form>';
      html += '<div class="scene-row">';
      html += '<button type="button" class="mini-btn" data-call>' + (callState === "idle" ? "模拟来电" : callState === "ring" ? "接听" : "挂断") + "</button>";
      html += '<button type="button" class="mini-btn" data-record ' + (callState === "live" ? "" : "disabled") + ">" + (recording ? "停止纪要" : "通话纪要") + "</button>";
      html += '<button type="button" class="mini-btn" data-recall>撤回我的上一条</button></div>';
      html += '<p class="demo-note">私聊帧只投递给会话双方。撤回窗口是发出后 2 分钟，以服务端时间为准。录音在设备上混音，不经过服务器转发媒体；没勾选全员知情同意的提交会返回 400。</p>';
      imRoot.innerHTML = html;
    }
    imRoot.addEventListener("submit", function (event) {
      var form = event.target.closest("[data-composer]");
      if (!form) return;
      event.preventDefault();
      var input = form.elements.text;
      var text = input.value.trim();
      if (!text) return;
      messages.push({ who: "我", mine: true, text: text, recalled: false });
      renderIm();
    });
    imRoot.addEventListener("click", function (event) {
      if (event.target.closest("[data-call]")) {
        callState = callState === "idle" ? "ring" : callState === "ring" ? "live" : "idle";
        if (callState !== "live") recording = false;
        renderIm();
      } else if (event.target.closest("[data-record]")) {
        if (callState !== "live") return;
        recording = !recording;
        renderIm();
      } else if (event.target.closest("[data-recall]")) {
        for (var i = messages.length - 1; i >= 0; i -= 1) {
          if (messages[i].mine && !messages[i].recalled) {
            messages[i].recalled = true;
            break;
          }
        }
        renderIm();
      }
    });
    renderIm();
  }

  /* ---------- 小助手 ---------- */
  var aiRoot = q("[data-ai]");
  if (aiRoot) {
    var aiOn = false;
    function renderAi() {
      var html = '<p class="demo-flag">示例界面 · 未配置时助手关闭</p>';
      html += '<div class="pills" role="group" aria-label="助手配置"><button type="button" data-ai-mode="off" aria-pressed="' + (!aiOn ? "true" : "false") + '">未配置</button><button type="button" data-ai-mode="on" aria-pressed="' + (aiOn ? "true" : "false") + '">已配置演示</button></div>';
      if (!aiOn) {
        html += '<div class="off-state" role="status"><strong>AI 助手未配置</strong><p>FAMILY_AI_ENABLED 缺省为 false，且没有密钥时，/api/ai/chat 返回 503。历史接口仍可读。</p></div>';
      } else {
        html += '<div class="ai-stream"><span class="tool">正在查询任务…</span><p>这周末林夏有一件「买米」，周宁有一件「整理阳台」。演示回答只覆盖当前用户原本就能看到的数据，工具调用会转发这个用户自己的令牌。</p></div>';
      }
      html += '<p class="demo-note">小助手历史按用户和家庭保存在 family_ai，不写入即时消息库。最近 40 条可以换设备接着看。</p>';
      aiRoot.innerHTML = html;
    }
    aiRoot.addEventListener("click", function (event) {
      var mode = event.target.closest("[data-ai-mode]");
      if (!mode) return;
      aiOn = mode.getAttribute("data-ai-mode") === "on";
      renderAi();
    });
    renderAi();
  }

  /* ---------- 四端 ---------- */
  var clients = q("[data-clients]");
  if (clients) {
    bindSwitch(qa("[data-client]", clients), function (button) {
      var name = button.getAttribute("data-client");
      qa("[data-client]", clients).forEach(function (item) {
        var on = item === button;
        item.setAttribute("aria-selected", on ? "true" : "false");
        item.tabIndex = on ? 0 : -1;
      });
      qa("[data-client-panel]", clients).forEach(function (panel) {
        panel.hidden = panel.getAttribute("data-client-panel") !== name;
      });
    });
  }

  /* ---------- 架构 ---------- */
  var catalog = {
    clients: {
      title: "四类客户端",
      id: "apps/",
      body: "管理端、移动端、家庭微信小程序、档案微信小程序共用业务接口。能碰到什么，由已校验会话里的家庭、角色和 client 决定。",
      points: ["管理端只接受 ADMIN 且 client=admin 的会话。", "家庭端与移动端登录 client=family。", "档案端登录 client=archive，服务端再收窄路径。"],
      chips: [["Maven 以外", "na"], ["界面在 apps/", "ok"]]
    },
    gateway: {
      title: "统一入口",
      id: "family-gateway · :8080",
      body: "API 入口、路由、跨域和 JWT 前置校验。网关不存放业务表。WebSocket 用 lb:ws:// 转发 /ws/im 与 /ws/call。",
      points: ["匿名放行登录、密码登录和注册。", "注册仍必须持有管理员发放的邀请码。", "本地 CORS 放行 5173–5176。"],
      chips: [["Maven", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    user: {
      title: "成员与登录",
      id: "family-user-svc · :8081",
      body: "白名单、邀请码注册、会话、注销、家庭关系与角色。密码只存 BCrypt。每个家庭最多十位启用成员。",
      points: ["客户端只接受 admin、family、archive。", "家庭编号来自邀请码，注册人不能自选。", "微信订阅消息的凭证、配额和发送都收在这个服务；未配置则关闭。"],
      chips: [["Maven", "ok"], ["路由 /api/auth /api/users", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    content: {
      title: "家庭内容",
      id: "family-content-svc · :8082",
      body: "相册、动态、日历、纪念日、任务和公告。列表支持关键字、状态和分页。家庭条件与关键字用 and 分组，避免串户。",
      points: ["任务状态：待开始、进行中、已完成、逾期。", "文件删除事件会摘掉内容里的文件引用。", "管理端任务指标来自 /api/tasks/stats，不拿当前页相加。"],
      chips: [["Maven", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    file: {
      title: "文件",
      id: "family-file-svc · :8087",
      body: "私有文件上传、下载授权和元数据。有本地实现，也有可插拔的 S3 兼容适配器。编排里目前挂的是本地卷。",
      points: ["下载需要鉴权，客户端先换本地临时地址再打开。", "对象存储的真实验收仍在上线清单里。"],
      chips: [["Maven", "ok"], ["路由 /api/files", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"], ["对象存储验收", "gap"]]
    },
    archive: {
      title: "档案与健康",
      id: "family-archive-svc · :8088",
      body: "家庭档案、用药计划和复诊。正文加密保存，可见范围是 PRIVATE 或 FAMILY。管理员可看近 30 天访问汇总。",
      points: ["设为仅本人时，其他成员和管理员都看不到。", "家庭端与移动端当天提醒一次未服药和当天复诊。", "用药与复诊的微信订阅模板还没接上，扫描不会发订阅消息。"],
      chips: [["Maven", "ok"], ["路由 /api/archives", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    im: {
      title: "即时消息",
      id: "family-im-svc · :8089",
      body: "会话、文本 / 图片 / 语音 / 文件、已读和 WebSocket。新消息在事务提交后推送；断线时退回轮询。",
      points: ["私聊按双方投递，不进全家广播。", "两分钟内可撤回，界面留「此消息已撤回」。", "领域事件经 Outbox 和 Redis 扇出成 refresh。"],
      chips: [["Maven", "ok"], ["路由 /api/im /ws/im", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    media: {
      title: "实时通话",
      id: "family-media-svc · :8090",
      body: "通话状态、WebSocket 信令、TURN 时效凭据和通话记录。默认仍是 WebRTC mesh，最多 8 人。LiveKit SFU 的入房凭证已经能签，默认关闭，打开后上限 20 人，mesh 可以整段退回。",
      points: ["JoinToken 只签给这通通话里仍在邀请或已加入的人，identity 取会话里的用户，不信客户端自报身份。", "跨家庭的通话号按不存在处理。语音通话的凭证只允许麦克风。", "代码已在仓库里。公网部署和多人压测还没有做成已完成的验收。"],
      chips: [["Maven", "ok"], ["路由 /api/media /ws/call", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"], ["SFU 默认关闭", "gap"]]
    },
    ai: {
      title: "家庭小助手",
      id: "family-ai-svc · :8091",
      body: "用当前用户自己的令牌查询任务、日程、纪念日，并搜索动态、相册、公告、档案和文件。未配置模型时关闭。",
      points: ["响应是 SSE。工具轮数默认上限 3。", "历史按用户和家庭保留最近 40 条，不进 IM。", "管理端有开关页；家庭端和移动端在聊天里置顶入口。"],
      chips: [["Maven", "ok"], ["路由 /api/ai", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"], ["缺省关闭", "gap"]]
    },
    iot: {
      title: "家居设备",
      id: "family-iot-svc · :8092",
      body: "红外直控。没有 Home Assistant 绑定，没有 demo://local，也没有预置设备。成员通过 /api/iot/devices 录入，来源固定为 IR，命令只更新本家庭快照并写命令日志。",
      points: ["白名单含灯、插座、空调温度 16–35、模式、风速，以及电视音响的音量、静音、频道和播放。越界或非白名单返回 400。", "场景 POST /api/iot/scenes 记下当前可控制设备的状态，激活时按 Home Assistant scene.turn_on 的方式重放命令。传感器用 device_class 区分温度、湿度、电量、照度和功率。", "状态变化经 Outbox 发出 device.state。服务不连中枢 WebSocket。探测接口对已有设备固定返回 ok=true、realHardware=false。", "删除只删这一台 IR 设备。已经没有解绑接口，也不会按家庭清空快照。编排仍传入的白名单和加密密钥，当前服务不再读取。"],
      chips: [["Maven", "ok"], ["路由 /api/iot", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    ledger: {
      title: "家庭账本",
      id: "family-ledger-svc · :8093",
      body: "支出和收入按整数分记账。分类固定七种。支出要写垫付人和分摊，合计必须等于这笔账。收入记在收款人名下、不分摊。",
      points: ["本月收支和每人净额按整月在服务端计算。", "改删只限记账人或管理员。", "家庭编号只取已校验会话。"],
      chips: [["Maven", "ok"], ["路由 /api/ledger", "ok"], ["Dockerfile", "ok"], ["compose", "ok"], ["Prometheus", "ok"]]
    },
    common: {
      title: "family-common",
      id: "公共模块",
      body: "统一响应、分页归一化、全局异常、业务指标和请求追踪过滤器。不单独启动，也不进网关路由。",
      points: ["PageQuery 把 page/size 收口，上限 500。"],
      chips: [["Maven", "ok"], ["独立进程", "na"], ["Dockerfile", "na"]]
    },
    security: {
      title: "family-security",
      id: "公共模块",
      body: "校验 JWT，得到 userId、householdId、role、client。档案客户端在这里被限制路径。也负责 OpenAPI 与 Feign 透传 X-Request-Id。",
      points: ["issuer 固定为 family-home。", "角色只有 ADMIN 和 MEMBER。"],
      chips: [["Maven", "ok"], ["独立进程", "na"]]
    },
    messaging: {
      title: "family-messaging",
      id: "公共模块",
      body: "Outbox、RabbitMQ、Redis 票据、在线连接和幂等锁。已发布事件默认保留 7 天。",
      points: ["实时帧跨实例走 Redis family:ws:event。"],
      chips: [["Maven", "ok"], ["独立进程", "na"]]
    },
    api: {
      title: "family-api",
      id: "公共模块",
      body: "服务之间的 Feign 契约，目前覆盖用户与文件，以及成员缓存。调用失败有回退，避免把下游异常直接变成脏数据。",
      points: ["AI 服务另有自己的下游客户端，仍转发用户令牌。"],
      chips: [["Maven", "ok"], ["独立进程", "na"]]
    },
    mysql: {
      title: "MySQL",
      id: "infra · 3306",
      body: "生产配置面向 MySQL 8.4，每个服务自己的库。本地开发用各自的 H2，不在这个页面上写账号口令。",
      points: ["与 Nacos 的实例联调仍是上线验收项。"],
      chips: [["compose", "ok"], ["联调验收", "gap"]]
    },
    nacos: {
      title: "Nacos",
      id: "infra · 8848",
      body: "服务注册与发现。网关用服务名做 lb:// 路由。",
      points: ["鉴权令牌由环境变量注入，不写进页面。"],
      chips: [["compose", "ok"], ["联调验收", "gap"]]
    },
    redis: {
      title: "Redis",
      id: "infra · 6379",
      body: "限流、在线连接、WebSocket 跨实例扇出和一次性票据。",
      points: ["口令走环境变量。"],
      chips: [["compose", "ok"]]
    },
    rabbit: {
      title: "RabbitMQ",
      id: "infra · 5672",
      body: "领域事件总线。业务服务写 Outbox，再投递；im-svc 消费后通知在线客户端。",
      points: ["竞争消费下，刷新必须经 Redis 扇出到所有实例。"],
      chips: [["compose", "ok"]]
    },
    object: {
      title: "对象存储",
      id: "文件服务适配器",
      body: "S3 兼容适配器已经在文件服务里，编排当前使用本地卷。真实对象存储的验收还没写成完成项。",
      points: ["页面不提供桶名、密钥或地址。"],
      chips: [["代码适配器", "ok"], ["真实验收", "gap"]]
    },
    coturn: {
      title: "coturn",
      id: "infra · 3478",
      body: "TURN 中继。时效凭据用 HMAC-SHA1。编排使用 host 网络，监听 3478，中继端口 49160–49200。",
      points: ["公网穿透和压测仍是上线验收项。"],
      chips: [["compose", "ok"], ["公网压测", "gap"]]
    },
    ir: {
      title: "家庭侧红外",
      id: "不在平台进程内",
      body: "平台不部署 Home Assistant，也不保存中枢地址或令牌。命令在 family-iot-svc 里更新快照。代码把物理遥控留给家庭侧红外发射器，本服务没有出站连接去驱动它。",
      points: ["没有 demo://local，迁移也不再写入演示设备。"],
      chips: [["平台内模拟", "ok"], ["中枢绑定", "na"]]
    },
    model: {
      title: "可选模型服务",
      id: "family-ai-svc 上游",
      body: "对话和通话转写都依赖外部模型。未配置时助手与转写返回 503，其余家庭功能照常。",
      points: ["密钥只走环境变量或管理端保存，不进仓库，也不进这个页面。"],
      chips: [["缺省关闭", "gap"]]
    }
  };

  var archDetail = q("[data-arch-detail]");
  function selectNode(id) {
    var item = catalog[id];
    if (!item || !archDetail) return;
    qa(".node").forEach(function (node) {
      var on = node.getAttribute("data-node") === id;
      node.classList.toggle("is-on", on);
      node.setAttribute("aria-pressed", on ? "true" : "false");
    });
    var chips = item.chips.map(function (chip) {
      return '<span class="' + esc(chip[1]) + '">' + esc(chip[0]) + "</span>";
    }).join("");
    var points = item.points.map(function (point) { return "<li>" + esc(point) + "</li>"; }).join("");
    archDetail.innerHTML = '<p class="demo-flag">来自当前仓库</p><h3>' + esc(item.title) + '</h3><p class="id">' + esc(item.id) + "</p><p>" + esc(item.body) + "</p><ul class=\"plain-list\">" + points + '</ul><div class="status-pills">' + chips + "</div>";
  }
  qa(".node").forEach(function (node) {
    node.setAttribute("role", "button");
    node.setAttribute("tabindex", "0");
    node.setAttribute("aria-pressed", "false");
    function activate() { selectNode(node.getAttribute("data-node")); }
    node.addEventListener("click", activate);
    node.addEventListener("keydown", function (event) {
      if (event.key === "Enter" || event.key === " ") {
        event.preventDefault();
        activate();
      }
    });
  });
  if (archDetail) selectNode("gateway");

  qa("[data-jump]").forEach(function (button) {
    button.addEventListener("click", function () {
      var id = button.getAttribute("data-jump");
      selectNode(id);
      var target = document.getElementById("architecture");
      if (target) target.scrollIntoView({ behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "auto" : "smooth" });
    });
  });
})();
