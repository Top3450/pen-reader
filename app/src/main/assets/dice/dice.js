/* ถ้วยเต๋าเสมือน: ลูกเต๋า 3D กลิ้งในถ้วยด้วยฟิสิกส์จริง (three.js + cannon.js)
 * ขับด้วยการขยับมือถือ (window.diceMotion จากแอพ) และเสียงดัง (window.diceSound)
 * ผลมาจากการจำลองเอง ไม่ได้อ่านจากเต๋าจริง */
(function () {
  'use strict';

  // ---------- ค่าคงที่ ----------
  var R = 3.0;          // รัศมีถ้วย
  var H = 3.4;          // ความสูงถ้วย
  var HALF = 0.5;       // ครึ่งความยาวด้านเต๋า
  var FACE_VALUES = [1, 6, 2, 5, 3, 4]; // +x,-x,+y,-y,+z,-z (ด้านตรงข้ามรวมได้ 7)
  var AXES = [[1, 0, 0], [-1, 0, 0], [0, 1, 0], [0, -1, 0], [0, 0, 1], [0, 0, -1]];
  var PIPS = {
    1: [[.5, .5]],
    2: [[.27, .27], [.73, .73]],
    3: [[.27, .27], [.5, .5], [.73, .73]],
    4: [[.27, .27], [.73, .27], [.27, .73], [.73, .73]],
    5: [[.27, .27], [.73, .27], [.5, .5], [.27, .73], [.73, .73]],
    6: [[.28, .25], [.72, .25], [.28, .5], [.72, .5], [.28, .75], [.72, .75]]
  };

  var $ = function (id) { return document.getElementById(id); };
  var store = {
    get: function (k, d) { try { var v = localStorage.getItem(k); return v === null ? d : JSON.parse(v); } catch (e) { return d; } },
    set: function (k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) { } }
  };

  // ---------- หน้าเต๋า ----------
  function roundRect(g, x, y, w, h, r) {
    g.beginPath();
    g.moveTo(x + r, y);
    g.arcTo(x + w, y, x + w, y + h, r);
    g.arcTo(x + w, y + h, x, y + h, r);
    g.arcTo(x, y + h, x, y, r);
    g.arcTo(x, y, x + w, y, r);
    g.closePath();
  }
  function faceCanvas(v, size) {
    var c = document.createElement('canvas');
    c.width = c.height = size;
    var g = c.getContext('2d');
    g.fillStyle = '#cfc8ba';
    g.fillRect(0, 0, size, size);
    var pad = size * 0.03;
    g.fillStyle = '#f6f3ec';
    roundRect(g, pad, pad, size - 2 * pad, size - 2 * pad, size * 0.17);
    g.fill();
    var grd = g.createRadialGradient(size * .38, size * .32, size * .08, size * .5, size * .5, size * .78);
    grd.addColorStop(0, 'rgba(255,255,255,0)');
    grd.addColorStop(1, 'rgba(110,98,80,.30)');
    g.fillStyle = grd;
    roundRect(g, pad, pad, size - 2 * pad, size - 2 * pad, size * 0.17);
    g.fill();
    PIPS[v].forEach(function (p) {
      g.beginPath();
      g.arc(p[0] * size, p[1] * size, size * (v === 1 ? 0.13 : 0.085), 0, Math.PI * 2);
      g.fillStyle = v === 1 ? '#d62839' : '#1a1f2b';
      g.fill();
    });
    return c;
  }

  // ---------- ภาพ 3D ----------
  var canvas = $('c');
  var renderer = new THREE.WebGLRenderer({ canvas: canvas, antialias: true });
  renderer.setPixelRatio(Math.min(2, window.devicePixelRatio || 1));
  renderer.shadowMap.enabled = true;
  renderer.shadowMap.type = THREE.PCFSoftShadowMap;
  var scene = new THREE.Scene();
  scene.background = new THREE.Color(0x0b1224);
  var camera = new THREE.PerspectiveCamera(40, 1, 0.1, 100);
  var target = new THREE.Vector3(0, 1.1, 0);

  scene.add(new THREE.HemisphereLight(0xcfe3ff, 0x0b1224, 0.75));
  var sun = new THREE.DirectionalLight(0xffffff, 0.85);
  sun.position.set(4, 11, 6);
  sun.castShadow = true;
  sun.shadow.mapSize.set(1024, 1024);
  sun.shadow.camera.left = -5; sun.shadow.camera.right = 5;
  sun.shadow.camera.top = 5; sun.shadow.camera.bottom = -5;
  scene.add(sun);

  var cup = new THREE.Group();
  scene.add(cup);
  var base = new THREE.Mesh(
    new THREE.CylinderGeometry(R + 0.3, R + 0.45, 0.35, 64),
    new THREE.MeshPhongMaterial({ color: 0x1d3f8f, shininess: 40 }));
  base.position.y = -0.18;
  base.receiveShadow = true;
  cup.add(base);
  var floorMesh = new THREE.Mesh(new THREE.CircleGeometry(R, 64), new THREE.MeshPhongMaterial({ color: 0x163579 }));
  floorMesh.rotation.x = -Math.PI / 2;
  floorMesh.position.y = 0.005;
  floorMesh.receiveShadow = true;
  cup.add(floorMesh);
  var wallMat = new THREE.MeshPhongMaterial({
    color: 0x3a74ff, transparent: true, opacity: 0.16, side: THREE.DoubleSide, depthWrite: false, shininess: 90
  });
  var wall = new THREE.Mesh(new THREE.CylinderGeometry(R, R, H, 64, 1, true), wallMat);
  wall.position.y = H / 2;
  cup.add(wall);
  var rimMat = new THREE.MeshBasicMaterial({ color: 0x4de3ff });
  [0.03, H].forEach(function (y) {
    var rim = new THREE.Mesh(new THREE.TorusGeometry(R, 0.05, 8, 128), rimMat);
    rim.rotation.x = Math.PI / 2;
    rim.position.y = y;
    cup.add(rim);
  });
  var lid = new THREE.Group();
  var lidTop = new THREE.Mesh(new THREE.CircleGeometry(R, 64), new THREE.MeshPhongMaterial({ color: 0x2a5bd6, shininess: 80 }));
  lidTop.rotation.x = -Math.PI / 2;
  lidTop.position.y = H;
  lid.add(lidTop);
  var knob = new THREE.Mesh(new THREE.SphereGeometry(0.45, 24, 16), new THREE.MeshPhongMaterial({ color: 0x4de3ff, shininess: 90 }));
  knob.position.y = H + 0.3;
  lid.add(knob);
  lid.visible = false;
  cup.add(lid);

  var faceMats = FACE_VALUES.map(function (v) {
    var tex = new THREE.CanvasTexture(faceCanvas(v, 128));
    tex.anisotropy = 4;
    return new THREE.MeshPhongMaterial({ map: tex, shininess: 60 });
  });
  var dieGeo = new THREE.BoxGeometry(HALF * 2, HALF * 2, HALF * 2);

  // ---------- ฟิสิกส์ ----------
  var world = new CANNON.World();
  world.gravity.set(0, -40, 0);
  world.broadphase = new CANNON.NaiveBroadphase();
  world.solver.iterations = 14;
  var matCup = new CANNON.Material('cup');
  var matDie = new CANNON.Material('die');
  // ค่าฟิสิกส์ที่เทรนได้ (ปรับให้เสียงกระทบและเวลานิ่งตรงกับของจริง)
  var P = { gain: 9, hit: 1, rest: 0.35, fric: 0.28, damp: 0.08 };
  var savedP = store.get('dice.params', null);
  if (savedP) for (var pk in savedP) if (pk in P) P[pk] = +savedP[pk];
  var cmCup = new CANNON.ContactMaterial(matCup, matDie, { friction: P.fric, restitution: P.rest });
  var cmDie = new CANNON.ContactMaterial(matDie, matDie, { friction: P.fric * 0.7, restitution: P.rest * 0.85 });
  world.addContactMaterial(cmCup);
  world.addContactMaterial(cmDie);
  function applyParams() {
    cmCup.friction = P.fric; cmCup.restitution = P.rest;
    cmDie.friction = P.fric * 0.7; cmDie.restitution = P.rest * 0.85;
    dice.forEach(function (d) { d.body.linearDamping = P.damp; d.body.angularDamping = P.damp; });
  }
  window.diceSetParams = function (j) {
    try {
      var o = typeof j === 'string' ? JSON.parse(j) : j;
      for (var k in o) if (k in P) P[k] = +o[k];
      store.set('dice.params', P);
      applyParams();
    } catch (e) { }
  };

  // ถ้วยทั้งใบเป็นวัตถุเดียวที่ขยับได้ (kinematic): ขยับตามถ้วยจริงในโหมดวิจัย
  function cupShapes(body) {
    body.addShape(new CANNON.Box(new CANNON.Vec3(R + 1, 0.5, R + 1)), new CANNON.Vec3(0, -0.5, 0));      // พื้น
    body.addShape(new CANNON.Box(new CANNON.Vec3(R + 1, 0.5, R + 1)), new CANNON.Vec3(0, H + 0.5, 0));   // ฝา
    var SEG = 28;
    for (var i = 0; i < SEG; i++) {
      var ang = i / SEG * Math.PI * 2;
      var wq = new CANNON.Quaternion();
      wq.setFromAxisAngle(new CANNON.Vec3(0, 1, 0), Math.PI / 2 - ang);
      body.addShape(new CANNON.Box(new CANNON.Vec3(R * Math.tan(Math.PI / SEG) + 0.15, H, 0.5)),
        new CANNON.Vec3(Math.cos(ang) * (R + 0.5), H / 2, Math.sin(ang) * (R + 0.5)), wq);
    }
  }
  var cupBody = new CANNON.Body({ mass: 0, material: matCup });
  cupBody.type = CANNON.Body.KINEMATIC;
  cupShapes(cupBody);
  world.add(cupBody);

  // ตำแหน่งถ้วยจริงจากกล้อง/คลิป (เมตร ในระนาบภาพ: x ขวา, y ลง)
  var pose = { x: 0, y: 0, t: -1e9, ox: null, oy: 0, dt: 0.05, tau: 0.05 };
  var POSE_SCALE = 66;   // ถ้วยจริงรัศมี ~4.5 ซม. = ถ้วยจำลองรัศมี 3 หน่วย
  window.diceCupPose = function (mx, my) {
    var now = performance.now();
    if (pose.ox === null || now - pose.t > 600) { pose.ox = mx; pose.oy = my; }
    else pose.dt += (Math.min(0.2, (now - pose.t) / 1000) - pose.dt) * 0.2;
    pose.ox += (mx - pose.ox) * 0.01;   // ค่อย ๆ ดึงจุดกึ่งกลางกลับ ให้ถ้วยอยู่กลางจอเมื่อหยุด
    pose.oy += (my - pose.oy) * 0.01;
    pose.x = (mx - pose.ox) * POSE_SCALE;
    pose.y = -(my - pose.oy) * POSE_SCALE;
    pose.tau = Math.max(0.03, Math.min(0.12, pose.dt * 0.8));
    pose.t = now;
  };

  // ---------- เสียงกระทบ + สั่น ----------
  var soundOn = store.get('dice.sound', true);
  var actx = null, noiseBuf = null, lastClick = 0, lastBuzz = 0;
  function audio() {
    if (actx) return actx;
    try {
      actx = new (window.AudioContext || window.webkitAudioContext)();
      noiseBuf = actx.createBuffer(1, Math.floor(actx.sampleRate * 0.04), actx.sampleRate);
      var d = noiseBuf.getChannelData(0);
      for (var k = 0; k < d.length; k++) d[k] = (Math.random() * 2 - 1) * Math.pow(1 - k / d.length, 3);
    } catch (e) { actx = null; }
    return actx;
  }
  function click(v) {
    var now = performance.now();
    if (window.Android && v > 7 && now - lastBuzz > 70) {
      lastBuzz = now;
      try { window.Android.vibrate(Math.min(25, Math.round(v))); } catch (e) { }
    }
    if (!soundOn || now - lastClick < 22) return;
    var a = audio();
    if (!a) return;
    lastClick = now;
    try {
      if (a.state === 'suspended') a.resume();
      var src = a.createBufferSource();
      src.buffer = noiseBuf;
      var f = a.createBiquadFilter();
      f.type = 'bandpass';
      f.frequency.value = 1800 + Math.random() * 2200;
      f.Q.value = 3;
      var g = a.createGain();
      g.gain.value = Math.min(0.9, v / 18);
      src.connect(f); f.connect(g); g.connect(a.destination);
      src.start();
    } catch (e) { }
  }

  // ---------- ลูกเต๋า ----------
  var dice = [];
  var MAX_DICE = 12;
  var count = Math.max(1, Math.min(MAX_DICE, store.get('dice.count', 2)));
  // ---------- หน้าเริ่ม: วางเต๋านิ่งบนพื้นถ้วย ให้หน้าที่กำหนดอยู่ด้านบน ----------
  var QDEF = [[0, 0, 1, Math.PI / 2], [0, 0, 1, -Math.PI / 2], [0, 1, 0, 0], [1, 0, 0, Math.PI], [1, 0, 0, -Math.PI / 2], [1, 0, 0, Math.PI / 2]];
  function faceUpQuat(v, yaw) {
    var d = QDEF[FACE_VALUES.indexOf(v)];
    var q1 = new CANNON.Quaternion();
    q1.setFromAxisAngle(new CANNON.Vec3(d[0], d[1], d[2]), d[3]);
    var qy = new CANNON.Quaternion();
    qy.setFromAxisAngle(new CANNON.Vec3(0, 1, 0), yaw);
    return qy.mult(q1);
  }
  function currentFaces() { return dice.map(function (d) { return topInfo(d.body).value; }); }
  function notifyStart() {
    var cf = currentFaces();
    store.set('dice.faces', cf);   // จำหน้าปัจจุบันไว้ เปิดหน้าใหม่จะได้ไม่สุ่มใหม่
    if (window.Android && window.Android.onStart) {
      try { window.Android.onStart(JSON.stringify(cf)); } catch (e) { }
    }
  }
  function placeResting(faces) {
    var n = dice.length, sc = n > 6 ? 0.72 : 1;
    dice.forEach(function (d, k) {
      var ring = n > 6 && k >= 6 ? 1 : 0;
      var inRing = n > 6 ? (ring ? n - 6 : 6) : n;
      var a = (ring ? k - 6 : k) / inRing * Math.PI * 2 + ring * 0.5;
      var rr = n === 1 ? 0 : (n > 6 ? (ring ? 2.2 : 1.0) : 1.4);
      d.body.position.set(cupBody.position.x + Math.cos(a) * rr, cupBody.position.y + HALF * sc + 0.005, Math.sin(a) * rr);
      var q = faceUpQuat(faces[k], Math.random() * Math.PI * 2);
      d.body.quaternion.set(q.x, q.y, q.z, q.w);
      d.body.velocity.set(0, 0, 0);
      d.body.angularVelocity.set(0, 0, 0);
    });
    store.set('dice.faces', faces.slice(0, n));
  }
  window.diceSetStart = function (faces) {
    if (!faces || !faces.length) return;
    var f = faces.slice(0, MAX_DICE).map(function (v) { return Math.max(1, Math.min(6, v | 0)); });
    count = f.length;
    store.set('dice.count', count);
    spawn(f);
    clearResult('หน้าเริ่ม: ' + f.join(' ') + ' · เขย่าได้เลย');
  };
  // ใช้หน้าที่กล้อง/คลิปอ่านได้ แต่ "ไม่เปลี่ยนจำนวนเต๋า" ที่ผู้ใช้ตั้งไว้
  // ถ้ากล้องเห็นจำนวนไม่ตรง จะใส่เท่าที่มี ที่เหลือคงหน้าเดิม
  window.diceApplyStartFaces = function (faces) {
    if (!faces || !faces.length || !dice.length) return;
    var f = faces.map(function (v) { return Math.max(1, Math.min(6, v | 0)); });
    var sc = dice.length > 6 ? 0.72 : 1;
    for (var k = 0; k < dice.length && k < f.length; k++) {
      var q = faceUpQuat(f[k], Math.random() * Math.PI * 2);
      dice[k].body.quaternion.set(q.x, q.y, q.z, q.w);
      dice[k].body.position.y = cupBody.position.y + HALF * sc + 0.005;
      dice[k].body.velocity.set(0, 0, 0);
      dice[k].body.angularVelocity.set(0, 0, 0);
    }
    reported = true;
    lastValues = null;
    var now = currentFaces();
    var note = f.length === dice.length ? '' : ' (กล้องเห็น ' + f.length + ' ลูก · ใช้ ' + Math.min(f.length, dice.length) + ' ลูกตามที่ตั้งไว้)';
    clearResult('หน้าเริ่ม: ' + now.join(' ') + note + ' · เขย่าได้เลย');
    notifyStart();
    snapshotRest();
  };

  function spawn(faces) {
    // จำหน้าที่แสดงอยู่ไว้ก่อน จะได้ไม่สุ่มใหม่เองตอนเปลี่ยนจำนวนหรือเปิดหน้าใหม่
    var keep = dice.map(function (d) { return topInfo(d.body).value; });
    var saved = store.get('dice.faces', []);
    dice.forEach(function (d) { world.remove(d.body); scene.remove(d.mesh); });
    dice = [];
    var sc = count > 6 ? 0.72 : 1;   // เต๋าเยอะ: ย่อลูกลงให้กลิ้งได้ไม่ซ้อนกัน
    for (var k = 0; k < count; k++) {
      var body = new CANNON.Body({ mass: 1, material: matDie, linearDamping: P.damp, angularDamping: P.damp });
      body.addShape(new CANNON.Box(new CANNON.Vec3(HALF * sc, HALF * sc, HALF * sc)));
      var ring = k < 6 ? 0 : 1;
      var inRing = ring === 0 ? Math.min(count, 6) : count - 6;
      var a = (k % 6) / inRing * Math.PI * 2 + ring * 0.5 + Math.random() * 0.3;
      var rr = count === 1 ? 0 : (ring === 0 ? 1.2 : 2.1);
      body.position.set(Math.cos(a) * rr, 0.6 + (k % 2) * 1.2 + ring * 0.4, Math.sin(a) * rr);
      body.quaternion.setFromEuler(Math.random() * 6.28, Math.random() * 6.28, Math.random() * 6.28);
      body.addEventListener('collide', function (e) {
        var v = 0;
        try { v = Math.abs(e.contact.getImpactVelocityAlongNormal()); } catch (err) { }
        if (v > 2.5) {
          click(v);
          // นับแบบเดียวกับตัวจับเสียงจริง: แรงพอได้ยิน และห่างกันอย่างน้อย 45 มิลลิวินาที
          var tn = performance.now();
          if (!reported && v > 4 && tn - lastHitT > 45) { rollHits++; lastHitT = tn; }
        }
      });
      world.add(body);
      var mesh = new THREE.Mesh(dieGeo, faceMats);
      mesh.scale.setScalar(sc);
      mesh.castShadow = true;
      mesh.visible = !covered;
      scene.add(mesh);
      dice.push({ body: body, mesh: mesh });
    }
    $('cnt').textContent = count + ' ลูก';
    if (window.Android && window.Android.onCount) { try { window.Android.onCount(count); } catch (e) { } }
    if (typeof updateCountButtons === 'function') updateCountButtons();
    // ไม่สุ่มหน้าเอง: ใช้หน้าที่ส่งมา > หน้าที่แสดงอยู่เดิม > หน้าที่บันทึกไว้ > 1
    var f = dice.map(function (_, k) {
      var v = faces ? faces[k] : (keep[k] || saved[k]);
      return v ? Math.max(1, Math.min(6, v | 0)) : 1;
    });
    placeResting(f);
    reported = true;
    lastValues = null;
    clearResult('แตะเต๋าเพื่อเปลี่ยนหน้าเริ่ม แล้วเขย่า');
    notifyStart();
    snapshotRest();
  }

  function topInfo(body) {
    var best = -2, idx = 0;
    for (var k = 0; k < 6; k++) {
      var v = body.quaternion.vmult(new CANNON.Vec3(AXES[k][0], AXES[k][1], AXES[k][2]));
      if (v.y > best) { best = v.y; idx = k; }
    }
    return { value: FACE_VALUES[idx], up: best };
  }

  // ---------- ผล ----------
  var covered = false;
  var lastValues = null;
  function setState(t) { $('state').textContent = t; }
  function clearResult(hint) {
    lastValues = null;
    $('faces').innerHTML = '';
    $('sum').textContent = '–';
    $('hint').textContent = hint || '';
  }
  function showResult() {
    if (!lastValues) return;
    $('faces').innerHTML = '';
    $('faces').classList.toggle('many', lastValues.length > 6);
    lastValues.forEach(function (v) { $('faces').appendChild(faceCanvas(v, 80)); });
    var total = lastValues.reduce(function (s, v) { return s + v; }, 0);
    if (lastValues.length === 1) $('sum').textContent = String(total);
    else if (lastValues.length <= 5) $('sum').textContent = lastValues.join(' + ') + ' = ' + total;
    else $('sum').textContent = 'รวม ' + total;
    $('hint').textContent = 'เขย่าใหม่ได้เลย';
  }

  // ---------- อินพุต: การขยับ + เสียง ----------
  var motion = { x: 0, y: 0, z: 0, t: -1e9 };
  var sound = 0, soundPrev = 0, lastBang = 0;
  var autoUntil = 0;
  window.diceMotion = function (ax, ay, az) {
    motion.x = ax; motion.y = ay; motion.z = az; motion.t = performance.now();
  };
  window.diceSound = function (level) { sound = Math.max(0, Math.min(1, level)); };
  window.addEventListener('devicemotion', function (e) {
    if (window.Android || !e.acceleration) return;
    window.diceMotion(e.acceleration.x || 0, e.acceleration.y || 0, e.acceleration.z || 0);
  });

  // ---------- โหมดวิจัย: การขยับมาจากกล้องที่ดูถ้วยจริง + เสียงกระทบจากไมค์ ----------
  var research = false;
  window.diceResearch = function (on) {
    research = !!on;
    $('title').textContent = research ? 'ถ้วยเต๋า: โหมดวิจัย' : 'ถ้วยเต๋าเสมือน';
    $('res').classList.toggle('on', research);
    clearResult(research ? 'เขย่าถ้วยจริงหน้ากล้อง ถ้วยจำลองจะขยับตาม' : 'เขย่ามือถือ หรือกดปุ่ม เขย่า');
    reported = true;
    resize();
  };
  // เสียงกระทบหนึ่งครั้ง (ตรวจจากไมค์) = เต๋าลูกหนึ่งชนผนัง
  window.diceHit = function (strength) {
    if (!dice.length) return;
    var s = Math.max(0, Math.min(1, strength)) * P.hit;
    var d = dice[Math.floor(Math.random() * dice.length)].body;
    var a = Math.random() * Math.PI * 2;
    d.velocity.x += Math.cos(a) * (3 + s * 9);
    d.velocity.z += Math.sin(a) * (3 + s * 9);
    d.velocity.y += 2 + s * 5;
    d.angularVelocity.x += (Math.random() - 0.5) * 18 * s;
    d.angularVelocity.z += (Math.random() - 0.5) * 18 * s;
    lastShake = performance.now();
    if (reported) beginRoll(lastShake, '');
    if (rec) rec.hits.push((performance.now() - rec.t0) / 1000);
  };

  var shakeOffset = new THREE.Vector3();
  var lastShake = -1e9, still = 0, reported = true, nudges = 0, rollStart = 0, rollHits = 0, lastHitT = 0;

  function applyShake(ax, ay, az, dt) {
    // ถ้วยขยับตามมือถือ เต๋าข้างในโดนแรงเฉื่อยทิศตรงข้าม
    var mag = Math.sqrt(ax * ax + ay * ay + az * az);
    var gain = P.gain;
    dice.forEach(function (d) {
      var b = d.body;
      b.velocity.x += -ax * gain * dt;
      b.velocity.y += Math.max(-ay * gain * dt, -ay * gain * dt * 0.4) + mag * 0.9 * dt;
      b.velocity.z += -az * gain * dt;
      b.angularVelocity.x += (Math.random() - 0.5) * mag * 1.6 * dt * 10;
      b.angularVelocity.y += (Math.random() - 0.5) * mag * 1.6 * dt * 10;
      b.angularVelocity.z += (Math.random() - 0.5) * mag * 1.6 * dt * 10;
    });
    shakeOffset.x += ax * 0.004;
    shakeOffset.y += ay * 0.003;
    shakeOffset.z += az * 0.004;
  }

  function step(dt, now) {
    var pAct = now - pose.t < 400;
    var tx = pAct ? Math.max(-4, Math.min(4, pose.x)) : 0;
    var ty = pAct ? Math.max(-0.5, Math.min(3, pose.y)) : 0;
    var tau = pAct ? pose.tau : 0.15;
    var cvx = (tx - cupBody.position.x) / tau, cvy = (ty - cupBody.position.y) / tau;
    var csp = Math.sqrt(cvx * cvx + cvy * cvy);
    if (csp > 50) { cvx *= 50 / csp; cvy *= 50 / csp; csp = 50; }
    cupBody.velocity.set(cvx, cvy, 0);
    if (pAct && csp > 2.5) {
      lastShake = now;
      nudges = 0;
      if (reported) beginRoll(now, '');
      setState('ถ้วยขยับตามของจริง');
    }
    var ax = 0, ay = 0, az = 0, active = false;
    if (now < autoUntil) {
      var t = now / 1000;
      ax = Math.sin(t * 23) * 22; ay = Math.cos(t * 31) * 16; az = Math.sin(t * 17 + 1) * 14;
      active = true;
    } else if (now - motion.t < 250) {
      var m = Math.sqrt(motion.x * motion.x + motion.y * motion.y + motion.z * motion.z);
      if (m > 1.6) { ax = motion.x; ay = motion.y; az = motion.z; active = true; }
    }
    if (active) {
      applyShake(ax, ay, az, dt);
      lastShake = now;
      nudges = 0;
      if (reported) beginRoll(now, covered ? 'ปิดถ้วยอยู่ เขย่าได้เต็มที่' : '');
      setState('กำลังเขย่า…');
    }
    // เสียงดังเป็นจังหวะ (เช่นเคาะโต๊ะ) = เต๋าเด้ง
    if (!research && sound > 0.3 && soundPrev <= 0.3 && now - lastBang > 150) {
      lastBang = now;
      dice.forEach(function (d) {
        d.body.velocity.y += 6 + sound * 10;
        d.body.velocity.x += (Math.random() - 0.5) * sound * 8;
        d.body.velocity.z += (Math.random() - 0.5) * sound * 8;
        d.body.angularVelocity.x += (Math.random() - 0.5) * 20 * sound;
        d.body.angularVelocity.z += (Math.random() - 0.5) * 20 * sound;
      });
      lastShake = now;
      if (reported) beginRoll(now, '');
      setState('ได้ยินเสียง: เต๋าเด้ง');
    }
    soundPrev = sound;

    world.step(1 / 120, dt, 4);
    if (rec && !reported) {
      var tt = (now - rec.t0) / 1000;
      rec.pose.push([tt, cupBody.position.x, cupBody.position.y]);
      if (active) rec.acc.push([tt, ax, ay, az, dt]);
    }

    // รอจนเต๋านิ่ง แล้วอ่านหน้าบน
    if (!reported && now - lastShake > 350) {
      var calm = dice.every(function (d) {
        return d.body.velocity.norm() < 0.25 && d.body.angularVelocity.norm() < 0.45;
      });
      still = calm ? still + dt : 0;
      var forced = now - lastShake > 7000;   // กันรอนานเกิน
      if (still > 0.45 || forced) {
        var infos = dice.map(function (d) { return topInfo(d.body); });
        var cocked = -1;
        infos.forEach(function (inf, k) { if (inf.up < 0.93) cocked = k; });
        if (cocked >= 0 && nudges < 6 && !forced) {
          nudges++;
          var b = dice[cocked].body;   // เต๋าเอียงพิงกัน: เขี่ยเบา ๆ
          b.velocity.y += 4;
          b.angularVelocity.x += (Math.random() - 0.5) * 8;
          still = 0;
        } else {
          reported = true;
          lastValues = infos.map(function (inf) { return inf.value; });
          setTimeout(notifyStart, 0);
          if (window.Android && window.Android.onRollStats) {
            try {
              window.Android.onRollStats(JSON.stringify({
                hits: rollHits, dur: Math.max(0, (lastShake - rollStart) / 1000), settle: Math.max(0, (now - lastShake) / 1000)
              }));
            } catch (e) { }
          }
          var finished = rec;
          rec = null;
          setTimeout(snapshotRest, 50);
          if (research && finished && finished.start && finished.start.length === dice.length) {
            analyzeRoll(finished);
          } else if (window.Android && window.Android.onPrediction) {
            try { window.Android.onPrediction(JSON.stringify(lastValues)); } catch (e) { }
          }
          if (covered) {
            $('faces').innerHTML = '';
            $('sum').textContent = '?';
            $('hint').textContent = 'กด เปิดถ้วย เพื่อดูผล';
            setState('เต๋านิ่งแล้ว');
          } else {
            showResult();
            setState(research ? 'ผลคาดการณ์ออกแล้ว' : 'ผลออกแล้ว');
          }
        }
      }
    }
  }

  // ---------- วิเคราะห์หลายรอบ: จำลองซ้ำด้วยการขยับถ้วยชุดเดิม ค่าที่ไม่รู้ต่างกันเล็กน้อย ----------
  var ENS_N = 64, rec = null, restState = null;
  function snapshotRest() {
    restState = dice.map(function (d) {
      return {
        p: [d.body.position.x - cupBody.position.x, d.body.position.y - cupBody.position.y, d.body.position.z],
        q: [d.body.quaternion.x, d.body.quaternion.y, d.body.quaternion.z, d.body.quaternion.w],
        face: topInfo(d.body).value
      };
    });
  }
  function beginRoll(now, hint) {
    reported = false;
    rollStart = now;
    rollHits = 0;
    clearResult(hint);
    rec = { t0: now, pose: [], acc: [], hits: [], start: restState ? restState.slice() : null };
  }
  function gauss() { return Math.sqrt(-2 * Math.log(Math.random() + 1e-12)) * Math.cos(2 * Math.PI * Math.random()); }
  function soundScore(h1, h2) {
    var m = 0, j = 0;
    for (var a = 0; a < h1.length; a++) {
      var t = h1[a];
      while (j < h2.length && h2[j] < t - 0.03) j++;
      if (j < h2.length && Math.abs(h2[j] - t) <= 0.03) { m++; j++; }
    }
    return 2 * m / (h1.length + h2.length + 1e-9);
  }
  function runOne(r) {
    var w = new CANNON.World();
    w.gravity.set(0, -40, 0);
    w.broadphase = new CANNON.NaiveBroadphase();
    w.solver.iterations = 10;
    var mc = new CANNON.Material('c2'), md = new CANNON.Material('d2');
    w.addContactMaterial(new CANNON.ContactMaterial(mc, md, { friction: P.fric, restitution: P.rest }));
    w.addContactMaterial(new CANNON.ContactMaterial(md, md, { friction: P.fric * 0.7, restitution: P.rest * 0.85 }));
    var cb = new CANNON.Body({ mass: 0, material: mc });
    cb.type = CANNON.Body.KINEMATIC;
    cupShapes(cb);
    w.add(cb);
    var p0 = r.pose.length ? r.pose[0] : [0, 0, 0];
    cb.position.set(p0[1], p0[2], 0);
    var n = r.start.length, sc = n > 6 ? 0.72 : 1, t = 0, last = -1, hits = [], bodies = [];
    r.start.forEach(function (st) {
      var b = new CANNON.Body({ mass: 1, material: md, linearDamping: P.damp, angularDamping: P.damp });
      b.addShape(new CANNON.Box(new CANNON.Vec3(HALF * sc, HALF * sc, HALF * sc)));
      // สิ่งที่ไม่รู้แน่ชัด: ตำแหน่งคลาด ~2 มม., มุมหมุนรอบแนวตั้งคลาด ±15°
      var qy = new CANNON.Quaternion();
      qy.setFromAxisAngle(new CANNON.Vec3(0, 1, 0), (Math.random() - 0.5) * 0.52);
      var q = qy.mult(new CANNON.Quaternion(st.q[0], st.q[1], st.q[2], st.q[3]));
      b.position.set(p0[1] + st.p[0] + gauss() * 0.12, p0[2] + st.p[1], st.p[2] + gauss() * 0.12);
      b.quaternion.set(q.x, q.y, q.z, q.w);
      b.addEventListener('collide', function (e) {
        var v = 0;
        try { v = Math.abs(e.contact.getImpactVelocityAlongNormal()); } catch (er) { }
        if (v > 4 && t - last > 0.045) { hits.push(t); last = t; }
      });
      w.add(b);
      bodies.push(b);
    });
    var dt = 1 / 120, pi = 0, ai = 0, calm = 0;
    var dur = Math.max(r.pose.length ? r.pose[r.pose.length - 1][0] : 0, r.acc.length ? r.acc[r.acc.length - 1][0] : 0);
    var end = dur + 3;
    while (t < end) {
      if (r.pose.length) {
        var tn = t + dt;
        while (pi < r.pose.length - 1 && r.pose[pi + 1][0] <= tn) pi++;
        var a0 = r.pose[pi], a1 = r.pose[Math.min(pi + 1, r.pose.length - 1)];
        var k = a1[0] > a0[0] ? Math.max(0, Math.min(1, (tn - a0[0]) / (a1[0] - a0[0]))) : 0;
        var tx = a0[1] + (a1[1] - a0[1]) * k, ty = a0[2] + (a1[2] - a0[2]) * k;
        cb.velocity.set((tx - cb.position.x) / dt, (ty - cb.position.y) / dt, 0);
      }
      while (ai < r.acc.length && r.acc[ai][0] <= t) {
        var s = r.acc[ai], mag = Math.sqrt(s[1] * s[1] + s[2] * s[2] + s[3] * s[3]), fdt = s[4];
        bodies.forEach(function (b) {
          b.velocity.x += -s[1] * P.gain * fdt;
          b.velocity.y += -s[2] * P.gain * fdt * 0.4 + mag * 0.9 * fdt;
          b.velocity.z += -s[3] * P.gain * fdt;
          b.angularVelocity.x += (Math.random() - 0.5) * mag * 16 * fdt;
          b.angularVelocity.y += (Math.random() - 0.5) * mag * 16 * fdt;
          b.angularVelocity.z += (Math.random() - 0.5) * mag * 16 * fdt;
        });
        ai++;
      }
      w.step(dt);
      t += dt;
      if (t > dur) {
        var still = bodies.every(function (b) { return b.velocity.norm() < 0.2 && b.angularVelocity.norm() < 0.4; });
        calm = still ? calm + dt : 0;
        if (calm > 0.5) break;
      }
    }
    return { faces: bodies.map(function (b) { return topInfo(b).value; }), hits: hits };
  }
  function analyzeRoll(r) {
    var res = [], i = 0;
    $('hint').textContent = 'กำลังจำลองซ้ำ 0/' + ENS_N + ' รอบ…';
    (function batch() {
      var until = performance.now() + 35;
      while (i < ENS_N && performance.now() < until) { res.push(runOne(r)); i++; }
      if (i < ENS_N) {
        $('hint').textContent = 'กำลังจำลองซ้ำ ' + i + '/' + ENS_N + ' รอบ…';
        setTimeout(batch, 0);
        return;
      }
      var keep = res, avg = -1;
      if (r.hits.length >= 3) {
        res.forEach(function (x) { x.score = soundScore(r.hits, x.hits); });
        keep = res.slice().sort(function (a, b) { return b.score - a.score; }).slice(0, Math.max(8, Math.floor(res.length / 2)));
        avg = keep.reduce(function (sum, x) { return sum + x.score; }, 0) / keep.length;
      }
      var probs = r.start.map(function () { return [0, 0, 0, 0, 0, 0]; });
      keep.forEach(function (x) { x.faces.forEach(function (f, k) { probs[k][f - 1] += 1 / keep.length; }); });
      var pick = probs.map(function (pr) { var m = 0; for (var v = 1; v < 6; v++) if (pr[v] > pr[m]) m = v; return m + 1; });
      var conf = probs.map(function (pr, k) { return pr[pick[k] - 1]; });
      $('hint').textContent = 'คาดการณ์จาก ' + keep.length + ' รอบ: ' + pick.join(' + ') +
        ' (มั่นใจ ' + conf.map(function (c) { return Math.round(c * 100) + '%'; }).join(', ') + ')';
      if (window.Android) {
        try {
          if (window.Android.onEnsemble) window.Android.onEnsemble(JSON.stringify({
            probs: probs, start: r.start.map(function (st) { return st.face; }), total: res.length, kept: keep.length, sound: avg
          }));
          if (window.Android.onPrediction) window.Android.onPrediction(JSON.stringify(pick));
        } catch (e) { }
      }
      window.__lastEnsemble = { probs: probs, pick: pick, kept: keep.length, sound: avg };
    })();
  }

  // ---------- แตะเต๋า = เปลี่ยนหน้าบน (ตอนเต๋านิ่ง) ----------
  var ray = new THREE.Raycaster(), tapStart = null;
  canvas.addEventListener('pointerdown', function (e) { tapStart = { x: e.clientX, y: e.clientY, t: performance.now() }; });
  canvas.addEventListener('pointerup', function (e) {
    if (!tapStart || covered || !reported) return;
    if (Math.abs(e.clientX - tapStart.x) > 12 || Math.abs(e.clientY - tapStart.y) > 12 || performance.now() - tapStart.t > 500) return;
    var rect = canvas.getBoundingClientRect();
    ray.setFromCamera(new THREE.Vector2((e.clientX - rect.left) / rect.width * 2 - 1, -((e.clientY - rect.top) / rect.height) * 2 + 1), camera);
    var hit = ray.intersectObjects(dice.map(function (d) { return d.mesh; }))[0];
    if (!hit) return;
    var d = dice.filter(function (x) { return x.mesh === hit.object; })[0];
    if (!d) return;
    var next = topInfo(d.body).value % 6 + 1;
    var sc = dice.length > 6 ? 0.72 : 1;
    var q = faceUpQuat(next, Math.random() * Math.PI * 2);
    d.body.quaternion.set(q.x, q.y, q.z, q.w);
    d.body.position.y = cupBody.position.y + HALF * sc + 0.005;
    d.body.velocity.set(0, 0, 0);
    d.body.angularVelocity.set(0, 0, 0);
    lastValues = null;
    clearResult('หน้าเริ่ม: ' + currentFaces().join(' ') + ' · เขย่าได้เลย');
    setState('ตั้งหน้าเริ่มแล้ว');
    notifyStart();
    snapshotRest();
  });

  // ---------- ไมค์รับเสียงภายนอก ----------
  window.diceMicState = function (on) {
    $('mic').textContent = on ? 'ไมค์: เปิด' : 'ไมค์: ปิด';
    $('mic').classList.toggle('on', !!on);
    if (!on) sound = 0;
  };

  // ---------- จัดกล้องให้พอดีจอ ----------
  function resize() {
    var w = window.innerWidth, h = window.innerHeight;
    renderer.setSize(w, h, false);
    camera.aspect = w / h;
    var vf = camera.fov * Math.PI / 180;
    var hf = 2 * Math.atan(Math.tan(vf / 2) * camera.aspect);
    var need = R + 1.3 + (research ? 3 : 0);
    var dist = Math.max(need / Math.tan(hf / 2), (H + 2.6) / Math.tan(vf / 2));
    var dir = new THREE.Vector3(0, 0.78, 0.63).normalize();
    camera.position.copy(target).addScaledVector(dir, dist);
    camera.position.y -= 0.2;
    camera.lookAt(target);
    camera.updateProjectionMatrix();
  }
  window.addEventListener('resize', resize);
  resize();

  // ---------- ปุ่ม ----------
  function setCovered(c) {
    covered = c;
    $('cover').textContent = c ? 'เปิดถ้วย' : 'ปิดถ้วย';
    $('cover').classList.toggle('on', c);
    lid.visible = c;
    wallMat.opacity = c ? 0.97 : 0.16;
    wallMat.depthWrite = c;
    wallMat.needsUpdate = true;
    dice.forEach(function (d) { d.mesh.visible = !c; });
    if (!c && reported && lastValues) { showResult(); setState('ผลออกแล้ว'); }
  }
  function updateCountButtons() {
    $('minus').disabled = count <= 1;
    $('plus').disabled = count >= MAX_DICE;
  }
  $('minus').onclick = function () { if (count > 1) { count--; store.set('dice.count', count); spawn(); reported = true; } };
  $('plus').onclick = function () { if (count < MAX_DICE) { count++; store.set('dice.count', count); spawn(); reported = true; } };
  $('shake').onclick = function () { audio(); autoUntil = performance.now() + 900; };
  $('cover').onclick = function () { setCovered(!covered); };
  $('snd').onclick = function () {
    soundOn = !soundOn;
    store.set('dice.sound', soundOn);
    $('snd').classList.toggle('on', soundOn);
    if (soundOn) audio();
  };
  $('snd').classList.toggle('on', soundOn);
  if (window.Android && window.Android.toggleMic) {
    $('mic').style.display = '';
    $('mic').onclick = function () { window.Android.toggleMic(); };
  }
  if (window.Android && window.Android.toggleResearch) {
    $('res').style.display = '';
    $('res').onclick = function () { window.Android.toggleResearch(); };
  }
  window.diceShakeNow = function () { autoUntil = performance.now() + 900; };

  // ---------- วนลูป ----------
  spawn();
  setState(window.Android ? 'พร้อม: เขย่ามือถือได้เลย' : 'พร้อม');
  var prev = performance.now();
  function frame(now) {
    var dt = Math.min(0.05, Math.max(0.001, (now - prev) / 1000));
    prev = now;
    step(dt, now);
    shakeOffset.multiplyScalar(Math.pow(0.02, dt));
    shakeOffset.clampLength(0, 0.35);
    cup.position.set(cupBody.position.x + shakeOffset.x, cupBody.position.y + shakeOffset.y, cupBody.position.z + shakeOffset.z);
    dice.forEach(function (d) {
      d.mesh.position.set(d.body.position.x + shakeOffset.x, d.body.position.y + shakeOffset.y, d.body.position.z + shakeOffset.z);
      d.mesh.quaternion.set(d.body.quaternion.x, d.body.quaternion.y, d.body.quaternion.z, d.body.quaternion.w);
    });
    renderer.render(scene, camera);
    requestAnimationFrame(frame);
  }
  requestAnimationFrame(frame);
})();
