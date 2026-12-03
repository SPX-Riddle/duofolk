/** Only raster formats browsers decode safely are previewed; SVG and HTML are always downloads. */
export const PREVIEWABLE_IMAGES = ['image/png', 'image/jpeg', 'image/gif', 'image/webp'];

export const fileSize = (bytes: number) =>
  bytes < 1024
    ? `${bytes} B`
    : bytes < 1024 * 1024
      ? `${(bytes / 1024).toFixed(bytes < 10240 ? 1 : 0)} KB`
      : `${(bytes / 1024 / 1024).toFixed(1)} MB`;

/** Browsers name pasted images generically ("image.png"); such names carry no information. */
export const meaningfulName = (name: string) =>
  /^image\.(png|jpe?g|gif|webp)$/i.test(name.trim()) ? undefined : name;
