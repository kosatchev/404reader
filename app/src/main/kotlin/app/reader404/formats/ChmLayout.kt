package app.reader404.formats


/** Fixed help layouts can reflow, fit without clipping, or retain their authored dimensions. */
internal object ChmLayout {
    @JvmStatic fun key(book: BookContent): String = "chm_layout_" + book.fingerprint



    @JvmStatic
    fun css(mode: String): String =
        when (mode) {
            "original" -> ""
            "fit" ->
                "html{overflow-x:hidden!important;overflow-y:auto!important}body{margin:0!important;position:relative!important;overflow:hidden!important}"
            else ->
                "html,body{width:auto!important;max-width:100%!important;min-width:0!important}body" +
                    " *{box-sizing:border-box;max-width:100%!important;overflow-wrap:anywhere!important;position:static!important;float:none!important}div,main,section,article,table,pre,blockquote{min-width:0!important;max-width:100%!important;width:auto!important}table{display:table!important;width:100%!important;table-layout:fixed!important}td,th{width:auto!important;white-space:normal!important}pre{white-space:pre-wrap!important}img,svg,video{max-width:100%!important;height:auto!important}"
        }

    const val FIT =
        """
(function(){
  function fitDocument(document,window){
  if(window.__readerFixedFit){window.__readerFixedFit();return}
  var wrapper=document.createElement('div');wrapper.id='readerFixedLayout';
  while(document.body.firstChild)wrapper.appendChild(document.body.firstChild);
  document.body.appendChild(wrapper);var pending=false,lastW=-1,lastH=-1,lastV=-1;
  function fit(){pending=false;var vw=Math.max(1,document.documentElement.clientWidth);
    wrapper.style.position='absolute';wrapper.style.left='0';wrapper.style.top='0';wrapper.style.transform='none';wrapper.style.width='auto';
    var w=Math.max(vw,wrapper.scrollWidth,wrapper.getBoundingClientRect().width);wrapper.style.width=w+'px';
    var h=Math.max(wrapper.scrollHeight,wrapper.getBoundingClientRect().height),scale=Math.min(1,vw/w);
    wrapper.style.transformOrigin='0 0';wrapper.style.transform='scale('+scale+')';
    document.body.style.setProperty('height',Math.ceil(h*scale)+'px','important');lastW=w;lastH=h;lastV=vw;
  }
  function queue(){if(!pending){pending=true;requestAnimationFrame(fit)}}
  window.__readerFixedFit=queue;window.addEventListener('resize',queue);document.addEventListener('load',queue,true);
  if(window.ResizeObserver)new ResizeObserver(function(){if(wrapper.scrollHeight!==lastH||wrapper.offsetWidth!==lastW||document.documentElement.clientWidth!==lastV)queue()}).observe(wrapper);
  queue();
  }
  if(window.ReaderScroll)window.ReaderScroll.configureFit(fitDocument);
  else fitDocument(document,window);
})()
"""


}
