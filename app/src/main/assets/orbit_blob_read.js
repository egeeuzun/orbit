// Blob'u sayfada okuyup parça parça Kotlin'e veren işlev (ES5). Kotlin bir
// sonraki parçayı ancak öncekini diske yazınca window[key](sıra) ile ister.
(function (url, token, key, size) {
  var bridge = window.OrbitBlob, blob = null, name = '';
  if (!bridge) return false;
  function fail() { bridge.fail(token); }

  window[key] = function (seq) {
    if (seq < 0) { blob = null; delete window[key]; return; }
    try {
      var reader = new FileReader();
      reader.onload = function () {
        var s = String(reader.result), i = s.indexOf(',');
        bridge.chunk(token, seq, i < 0 ? '' : s.substring(i + 1));
      };
      reader.onerror = fail;
      reader.readAsDataURL(blob.slice(seq * size, (seq + 1) * size));
    } catch (e) { fail(); }
  };

  function ready(b) {
    blob = b;
    bridge.ready(token, String(b.size), String(b.type || ''), String(name || ''));
  }

  // Kancanın sakladığı Blob: aynı kökenli çerçevelerde de aranır.
  function find(w, depth) {
    try {
      var m = w.__orbitDl;
      if (m) {
        name = name || m.name(url);
        if (m.get(url)) return m.get(url);
      }
      for (var i = 0; depth < 3 && i < w.frames.length; i++) {
        var b = find(w.frames[i], depth + 1);
        if (b) return b;
      }
    } catch (e) {}
    return null;
  }

  var found = find(window, 0);
  if (!name) {
    var links = document.querySelectorAll('a[download]');
    for (var i = 0; i < links.length; i++) {
      if (links[i].href === url) { name = links[i].getAttribute('download'); break; }
    }
  }
  if (found) { ready(found); return true; }
  try {
    var x = new XMLHttpRequest();
    x.open('GET', url, true);
    x.responseType = 'blob';
    x.onload = function () { if (x.response) ready(x.response); else fail(); };
    x.onerror = fail;
    x.send();
  } catch (e) { fail(); }
  return true;
})
