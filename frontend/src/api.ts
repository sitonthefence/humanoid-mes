export type Row = Record<string, any>;
let token = sessionStorage.getItem('mes-token') || '';
export function setToken(value: string) { token=value; value ? sessionStorage.setItem('mes-token',value) : sessionStorage.removeItem('mes-token'); }
export function hasToken() { return Boolean(token); }
async function failure(response: Response, path: string): Promise<Error> {
  const data=await response.json().catch(()=>({}));
  if(response.status===401 && path!='/auth/login') { setToken(''); window.dispatchEvent(new Event('mes-expired')); }
  return new Error(data.message || (response.status===403 ? '当前角色无权执行此操作' : `请求失败 (${response.status})`));
}
export async function request<T = any>(path: string, method='GET', body?: unknown): Promise<T> {
  const headers: Record<string,string> = {};
  if(token) headers.Authorization=`Bearer ${token}`;
  if(body && !(body instanceof FormData)) headers['Content-Type']='application/json';
  const response=await fetch(`/api${path}`, { method, headers, body: body instanceof FormData ? body : body ? JSON.stringify(body) : undefined });
  if(!response.ok) {
    throw await failure(response,path);
  }
  return response.json();
}
export async function download(path: string, filename: string) {
  const response=await fetch(`/api${path}`,{headers:{Authorization:`Bearer ${token}`}});
  if(!response.ok) throw await failure(response,path);
  const url=URL.createObjectURL(await response.blob());
  const anchor=document.createElement('a'); anchor.href=url; anchor.download=filename; anchor.click();
  setTimeout(()=>URL.revokeObjectURL(url),1000);
}
