package app.reader404;

import app.reader404.formats.BookContent;
import app.reader404.reader.BookStyle;

import android.app.AlertDialog;
import android.webkit.WebView;

/** Fixed help pages can be adapted, shrunk without clipping, or shown in their original layout. */
public final class ChmLayout {
  public static String key(BookContent book) {
    return "chm_layout_" + book.fingerprint;
  }

  public static String mode(MainActivity app, BookContent book) {
    String value = app.prefs.getString(key(book), "adapt");
    return value.equals("fit") || value.equals("original") ? value : "adapt";
  }

  public static String readerCss(MainActivity app, BookContent book) {
    String mode = mode(app, book);
    return (mode.equals("adapt") && ReadingTheme.override(app.prefs, "chm")
            ? BookStyle.css(app.prefs, app.palette, false)
            : "")
        + css(mode);
  }

  public static String css(String mode) {
    if (mode.equals("original")) return "";
    if (mode.equals("fit"))
      return "html{overflow-x:hidden!important;overflow-y:auto!important}body{margin:0!important;position:relative!important;overflow:hidden!important}";
    return "html,body{width:auto!important;max-width:100%!important;min-width:0!important}body"
               + " *{box-sizing:border-box;max-width:100%!important;overflow-wrap:anywhere!important;position:static!important;float:none!important}div,main,section,article,table,pre,blockquote{min-width:0!important;max-width:100%!important;width:auto!important}table{display:table!important;width:100%!important;table-layout:fixed!important}td,th{width:auto!important;white-space:normal!important}pre{white-space:pre-wrap!important}img,svg,video{max-width:100%!important;height:auto!important}";
  }

  public static final String FIT =
      """
(function(){
  if(window.__readerFixedFit){window.__readerFixedFit();return}
  var wrapper=document.createElement('div');wrapper.id='readerFixedLayout';
  while(document.body.firstChild)wrapper.appendChild(document.body.firstChild);
  document.body.appendChild(wrapper);var pending=false,lastW=-1,lastH=-1,lastV=-1;
  function fit(){pending=false;var vw=Math.max(1,document.documentElement.clientWidth);
    wrapper.style.position='absolute';wrapper.style.left='0';wrapper.style.top='0';wrapper.style.transform='none';wrapper.style.width='auto';
    var w=Math.max(vw,wrapper.scrollWidth,wrapper.getBoundingClientRect().width);wrapper.style.width=w+'px';
    var h=Math.max(wrapper.scrollHeight,wrapper.getBoundingClientRect().height),scale=Math.min(1,vw/w);
    wrapper.style.transformOrigin='0 0';wrapper.style.transform='scale('+scale+')';
    document.body.style.height=Math.ceil(h*scale)+'px';lastW=w;lastH=h;lastV=vw;
  }
  function queue(){if(!pending){pending=true;requestAnimationFrame(fit)}}
  window.__readerFixedFit=queue;window.addEventListener('resize',queue);document.addEventListener('load',queue,true);
  if(window.ResizeObserver)new ResizeObserver(function(){if(wrapper.scrollHeight!==lastH||wrapper.offsetWidth!==lastW||document.documentElement.clientWidth!==lastV)queue()}).observe(wrapper);
  queue();
})()
""";

  public static void apply(WebView view, String mode) {
    if (mode.equals("fit")) view.evaluateJavascript(FIT, null);
  }

  public static void choose(BookReaderSession reader) {
    String[] values = {"adapt", "fit", "original"};
    int selected = java.util.Arrays.asList(values).indexOf(mode(reader.app, reader.book));
    String[] labels = {
      reader.s(R.string.chm_layout_adapt),
      reader.s(R.string.chm_layout_fit),
      reader.s(R.string.chm_layout_original)
    };
    new AlertDialog.Builder(reader.app)
        .setTitle(R.string.chm_layout)
        .setSingleChoiceItems(
            labels,
            selected,
            (dialog, which) -> {
              dialog.dismiss();
              reader.withPosition(
                  () -> {
                    reader.app.prefs.edit().putString(key(reader.book), values[which]).apply();
                    reader.reloadReading();
                  });
            })
        .setNegativeButton(R.string.cancel, null)
        .show();
  }
}
