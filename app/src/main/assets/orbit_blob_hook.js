// blob: indirmeleri için belge başı kancası (her çerçevede; ES5).
// Siteler tıklamadan hemen sonra revokeObjectURL çağırıyor: Blob nesnesini
// elde tutup adres iptal edilse de okuyabiliyoruz. Adres iptal edilene kadar
// Blob zaten bellekte olduğundan ek maliyet yok. <a download> adı da burada
// yakalanır; WebView blob için dosya adı vermiyor.
(function () {
  var U = window.URL;
  if (window.__orbitDl || !U || !U.createObjectURL || !window.HTMLAnchorElement) return;
  var blobs = Object.create(null), names = Object.create(null), last = null;
  var create = U.createObjectURL, revoke = U.revokeObjectURL;

  U.createObjectURL = function (obj) {
    var u = create.apply(U, arguments);
    if (window.Blob && obj instanceof window.Blob) blobs[u] = obj;
    return u;
  };
  U.revokeObjectURL = function (u) {
    // Yalnızca tıklanan bağlantının Blob'u bir süre daha tutulur.
    if (u in names) setTimeout(function () { delete blobs[u]; delete names[u]; }, 10000);
    else delete blobs[u];
    return revoke.apply(U, arguments);
  };

  function note(a) {
    try {
      var h = a.href, n = a.getAttribute('download');
      if (!h) return;
      if (h.lastIndexOf('blob:', 0) === 0) names[h] = n || '';
      else if (n && h.lastIndexOf('data:', 0) === 0) last = { h: h, n: n };
    } catch (e) {}
  }
  // Belgeye eklenmemiş <a> için olay belgeye ulaşmaz; bu yüzden iki yöntem de sarılır.
  var proto = window.HTMLAnchorElement.prototype;
  var click = proto.click, dispatch = proto.dispatchEvent;
  proto.click = function () { note(this); return click.apply(this, arguments); };
  proto.dispatchEvent = function (e) {
    if (e && e.type === 'click') note(this);
    return dispatch.apply(this, arguments);
  };
  document.addEventListener('click', function (e) {
    for (var t = e.target; t; t = t.parentNode) {
      if (t.nodeName === 'A') { note(t); return; }
    }
  }, true);

  Object.defineProperty(window, '__orbitDl', {
    value: {
      get: function (u) { return blobs[u]; },
      name: function (u) { return names[u] || ''; },
      dataName: function (len, tail) {
        return last && last.h.length === len && last.h.slice(-tail.length) === tail ? last.n : '';
      }
    }
  });
})();
