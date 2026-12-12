/**
 * Links to a photo's pictures. Browsers keep these for a year, so raise the
 * version when a fix redraws pictures for files that have not changed. Keep in
 * step with IMAGE_VERSION in selects/util.py.
 */
const VERSION = 2;

export const thumbUrl = (sha: string) => `/api/thumb/${sha}?v=${VERSION}`;
export const previewUrl = (sha: string) => `/api/preview/${sha}?v=${VERSION}`;
/** The saved edit if there is one, otherwise the preview. */
export const resultUrl = (sha: string) => `/api/editor/result/${sha}?v=${VERSION}`;
export const enhanceUrl = (sha: string, grade: boolean, straighten: boolean) =>
  `/api/enhance/${sha}?preset=film&grade=${grade}&straighten=${straighten}&v=${VERSION}`;
