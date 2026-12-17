import { http } from './index'

export interface Announcement {
  id: string
  title: string
  content: string
  images: string[]
  status: 'DRAFT' | 'PUBLISHED' | 'WITHDRAWN'
  // The server serializes Java Longs as strings, including epoch milliseconds.
  createdAt: string | number
  publishedAt: string | number | null
  autoShown: boolean
}
export interface AnnouncementInput { title: string; content: string; images: string[] }

// http unwraps R<T> at runtime; use explicit response types for these calls.
type Result<T> = { data: T }
function form(input: AnnouncementInput, images: File[]) {
  const data = new FormData()
  data.append('announcement', new Blob([JSON.stringify(input)], { type: 'application/json' }))
  images.forEach(image => data.append('images', image))
  return data
}
export const announcementApi = {
  pending: () => http.get<never, Result<Announcement[]>>('/announcements/pending'),
  list: (admin = false, page = 0) => http.get<never, Result<Announcement[]>>(`/announcements${admin ? '/admin' : ''}`, { params: { page } }),
  detail: (id: string) => http.get<never, Result<Announcement>>(`/announcements/${encodeURIComponent(id)}`),
  claim: (id: string) => http.post<never, Result<Announcement | null>>(`/announcements/${encodeURIComponent(id)}/claim`),
  create: (input: AnnouncementInput, images: File[]) => http.post<never, Result<Announcement>>('/announcements/admin', form(input, images)),
  edit: (id: string, input: AnnouncementInput, images: File[]) => http.put(`/announcements/admin/${encodeURIComponent(id)}`, form(input, images)),
  publish: (id: string) => http.post(`/announcements/admin/${encodeURIComponent(id)}/publish`),
  withdraw: (id: string) => http.post(`/announcements/admin/${encodeURIComponent(id)}/withdraw`),
  imagePath: (id: string, index: number, admin = false) =>
    `/api/v1/announcements${admin ? '/admin' : ''}/${encodeURIComponent(id)}/images/${index}`,
}
