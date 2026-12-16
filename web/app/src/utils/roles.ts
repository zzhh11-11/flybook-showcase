/**
 * 角色判定。
 *
 * 后端存在两级管理角色：`ADMIN`（普通管理员）与 `SUPER_ADMIN`（超级管理员，
 * 拥有重置他人密码、升降级管理员等更高权限）。此前前端只放行 `ADMIN`，
 * 导致系统内置的超级管理员账号既看不到后台入口，也会被路由守卫重定向走。
 */
export const ADMIN_ROLES = ['ADMIN', 'SUPER_ADMIN'] as const;

export type AdminRole = (typeof ADMIN_ROLES)[number];

export function hasAdminAccess(role: string | null | undefined): boolean {
  return !!role && (ADMIN_ROLES as readonly string[]).includes(role);
}

export function isSuperAdmin(role: string | null | undefined): boolean {
  return role === 'SUPER_ADMIN';
}
