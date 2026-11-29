import { request, clearSession } from './http';
export async function login(input) {
  const data = await request('/auth/password-login', { method: 'POST', data: { ...input, client: 'admin' }, authenticated: false });
  localStorage.setItem('family_access_token', data.token);
}
/** 开放注册：必须携带管理员发放的邀请码，成功后直接写入令牌。 */
export async function register(input) {
  const data = await request('/auth/register', { method: 'POST', data: input, authenticated: false });
  localStorage.setItem('family_access_token', data.token);
}
export async function logout() {
  await request('/auth/logout', { method: 'POST' });
  clearSession();
}
/** 找回密码：匿名用手机号 + 管理员发放的一次性重置码自助设置新密码。 */
export const confirmReset = body =>
  request('/auth/password-reset-confirm', { method: 'POST', data: body, authenticated: false });
export const getProfile = () => request('/users/me');
export const getSession = () => request('/auth/session');
export async function changePassword(body) {
  await request('/auth/password', { method: 'PUT', body });
  clearSession();
}
