package app.reader404;

import app.reader404.reader.AppPalette;

import android.content.Context;
import android.graphics.*;
import android.view.View;

public final class Glyph extends View {
  public Glyph(Context c) {
    this(c, "file", AppPalette.forMode(false).foreground());
  }

  public final String kind;
  public final int color;
  public final Paint p = new Paint(3);

  public Glyph(Context c, String kind, int color) {
    super(c);
    this.kind = kind;
    this.color = color;
    setLayerType(View.LAYER_TYPE_SOFTWARE, null);
  }

  public static android.graphics.drawable.Drawable drawable(Context context, String kind, int color) {
    int size = Math.round(20 * context.getResources().getDisplayMetrics().density);
    Glyph icon = new Glyph(context, kind, color);
    icon.layout(0, 0, size * 2, size * 2);
    return new android.graphics.drawable.Drawable() {
      public void draw(Canvas canvas) {
        canvas.save();
        canvas.translate(getBounds().left - size / 2f, getBounds().top - size / 2f);
        icon.draw(canvas);
        canvas.restore();
      }

      public int getIntrinsicWidth() {
        return size;
      }

      public int getIntrinsicHeight() {
        return size;
      }

      public void setAlpha(int alpha) {}

      public void setColorFilter(ColorFilter filter) {}

      @SuppressWarnings("deprecation")
      public int getOpacity() {
        return PixelFormat.TRANSLUCENT;
      }
    };
  }

  public void line(Canvas c, float... points) {
    Path path = new Path();
    path.moveTo(points[0], points[1]);
    for (int i = 2; i < points.length; i += 2) path.lineTo(points[i], points[i + 1]);
    c.drawPath(path, p);
  }

  @Override
  protected void onDraw(Canvas c) {
    super.onDraw(c);
    c.save();
    float s = Math.min(getWidth(), getHeight()) / 48f;
    c.translate((getWidth() - 24 * s) / 2, (getHeight() - 24 * s) / 2);
    c.scale(s, s);
    p.setColor(color);
    p.setStrokeWidth(1.8f);
    p.setStrokeCap(Paint.Cap.ROUND);
    p.setStrokeJoin(Paint.Join.ROUND);
    p.setStyle(Paint.Style.STROKE);
    switch (kind) {
      case "fullscreen" -> {
        line(c, 3, 9, 3, 3, 9, 3);
        line(c, 15, 3, 21, 3, 21, 9);
        line(c, 3, 15, 3, 21, 9, 21);
        line(c, 15, 21, 21, 21, 21, 15);
      }
      case "fullscreen-exit" -> {
        line(c, 3, 9, 9, 9, 9, 3);
        line(c, 15, 3, 15, 9, 21, 9);
        line(c, 3, 15, 9, 15, 9, 21);
        line(c, 15, 21, 15, 15, 21, 15);
      }
      case "home" -> {
        line(c, 3, 11, 12, 3, 21, 11);
        line(c, 5, 10, 5, 21, 10, 21, 10, 15, 14, 15, 14, 21, 19, 21, 19, 10);
      }
      case "phone" -> {
        line(c, 7, 2, 17, 2, 17, 22, 7, 22, 7, 2);
        line(c, 10, 19, 14, 19);
      }
      case "image" -> {
        line(c, 3, 4, 21, 4, 21, 20, 3, 20, 3, 4);
        line(c, 4, 18, 10, 11, 14, 15, 17, 12, 21, 17);
        c.drawCircle(16, 8, 1.5f, p);
      }
      case "folder", "open" -> {
        line(c, 3, 6, 10, 6, 12, 9, 21, 9, 21, 20, 3, 20, 3, 6);
        if (kind.equals("open")) line(c, 8, 14, 12, 11, 16, 14);
      }
      case "chapters" -> {
        for (int y = 6; y <= 18; y += 6) {
          line(c, 8, y, 21, y);
          c.drawCircle(3, y, .8f, p);
        }
      }
      case "bookmark" -> line(c, 6, 3, 18, 3, 18, 21, 12, 17, 6, 21, 6, 3);
      case "history" -> {
        c.drawCircle(12, 12, 9, p);
        line(c, 12, 6, 12, 12, 16, 14);
      }
      case "back" -> {
        line(c, 14, 5, 7, 12, 14, 19);
        line(c, 7, 12, 21, 12);
      }
      case "forward" -> {
        line(c, 10, 5, 17, 12, 10, 19);
        line(c, 3, 12, 17, 12);
      }
      case "up" -> line(c, 5, 15, 12, 8, 19, 15);
      case "down" -> line(c, 5, 9, 12, 16, 19, 9);
      case "close" -> {
        line(c, 6, 6, 18, 18);
        line(c, 18, 6, 6, 18);
      }
      case "plus" -> {
        line(c, 5, 12, 19, 12);
        line(c, 12, 5, 12, 19);
      }
      case "search" -> {
        c.drawCircle(10, 10, 6, p);
        line(c, 15, 15, 21, 21);
      }
      case "copy" -> {
        c.drawRoundRect(8, 7, 20, 21, 2, 2, p);
        line(c, 15, 3, 4, 3, 4, 16);
      }
      case "code" -> {
        line(c, 7, 5, 1, 12, 7, 19);
        line(c, 17, 5, 23, 12, 17, 19);
        line(c, 14, 3, 10, 21);
      }
      case "more" -> {
        p.setStyle(Paint.Style.FILL);
        c.drawCircle(12, 5, 1.8f, p);
        c.drawCircle(12, 12, 1.8f, p);
        c.drawCircle(12, 19, 1.8f, p);
      }
      default -> {
        line(c, 5, 2, 15, 2, 20, 7, 20, 22, 5, 22, 5, 2);
        line(c, 14, 2, 14, 8, 20, 8);
        line(c, 8, 13, 16, 13);
        line(c, 8, 17, 16, 17);
      }
    }
    c.restore();
  }
}
