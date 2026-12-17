import { http } from './index'
import { appPath } from '@/utils/publicPath'

export interface LearningVideo {
  id: string
  title: string
  description: string
  hasCover: boolean
  playable: boolean
  createdAt: string | number
}

type Result<T> = { data: T }
const resource = (id: string) => `/learning-videos/${encodeURIComponent(id)}`
export const learningVideosApi = {
  list: (admin: boolean, page: number) =>
    http.get<never, Result<LearningVideo[]>>(`/learning-videos${admin ? '/admin' : ''}`, { params: { page } }),
  existing: () => http.get<never, Result<string[]>>('/learning-videos/admin/existing'),
  save: (id: string | null, title: string, description: string, cover: File | null, existing: string) => {
    const form = new FormData()
    form.append('title', title)
    form.append('description', description)
    if (cover) form.append('cover', cover)
    if (existing) form.append('existing', existing)
    return id
      ? http.put<never, Result<LearningVideo>>(`/learning-videos/admin/${encodeURIComponent(id)}`, form)
      : http.post<never, Result<LearningVideo>>('/learning-videos/admin', form)
  },
  upload: (id: string, file: File, onProgress: (percent: number) => void) =>
    http.put<never, Result<LearningVideo>>(`/learning-videos/admin/${encodeURIComponent(id)}/video`, file, {
      timeout: 0,
      headers: { 'Content-Type': 'application/octet-stream' },
      onUploadProgress: ({ loaded }) => onProgress(Math.min(100, Math.floor(loaded * 100 / file.size))),
    }),
  mediaSession: (id: string) => http.post(`${resource(id)}/media-session`),
  streamUrl: (id: string) => appPath(`/api/v1${resource(id)}/stream`),
  coverPath: (id: string, admin: boolean) =>
    admin ? `/api/v1/learning-videos/admin/${encodeURIComponent(id)}/cover` : `/api/v1${resource(id)}/cover`,
}
