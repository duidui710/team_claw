import { describe, expect, it } from 'vitest'
import { centerMdmRows, searchMdmRows } from '../mdmCenter'

describe('user-center master data presentation', () => {
  it('keeps Feishu test identities out of employee lists and preserves source codes', () => {
    const result = centerMdmRows([], [
      { sourceSystem: 'test:feishu', personCode: '', loginName: 'personal-test', displayName: '测试身份', effective: true, deleted: false },
      { sourceSystem: 'mdm:ciic', personCode: '2016574207539776', loginName: 'xuqin1', displayName: '徐勤', companyCode: '1001000200130016', departmentCode: '10010002001300160004', effective: true, deleted: false, stateVersion: 2 },
    ])
    expect(result.persons).toHaveLength(1)
    expect(result.persons[0]).toMatchObject({ code: '2016574207539776', username: 'xuqin1', company: '1001000200130016', department: '10010002001300160004', versionNumber: 2 })
  })
  it('reflects disabled and deleted organizations and people without inventing source status details', () => {
    const result = centerMdmRows([
      { sourceSystem: 'mdm:ciic', code: 'a', name: '启用组织', parentCode: 'parent', active: true, deleted: false, version: 0 },
      { sourceSystem: 'mdm:ciic', code: 'b', name: '停用组织', active: false, deleted: false },
      { sourceSystem: 'mdm:ciic', code: 'c', name: '已删除组织', active: true, deleted: true },
    ], [
      { sourceSystem: 'mdm:ciic', personCode: 'p1', loginName: 'inactive', displayName: '停用人员', effective: false, deleted: false },
      { sourceSystem: 'mdm:ciic', personCode: 'p2', loginName: 'deleted', displayName: '已删除人员', effective: true, deleted: true },
    ])
    expect(result.orgs.map(x => x.sysStatus)).toEqual(['启用', '停用', '停用'])
    expect(result.orgs[0]).toMatchObject({ managementUnit: 'parent', versionNumber: 0 })
    expect(result.persons.map(x => [x.empStatus, x.sysDelete, x.versionNumber])).toEqual([['不可用', '否', null], ['不可用', '是', null]])
    expect(result.persons.every(x => x.receivedAt === undefined)).toBe(true)
  })
  it('searches Chinese names and accounts while treating wildcard characters literally', () => {
    const rows = [
      { code: '1', name: '徐勤', username: 'XuQin1', versionNumber: 0 },
      { code: '2', name: '其他', email: 'a_b%test@example.com', versionNumber: 0 },
    ]
    expect(searchMdmRows(rows, '徐勤')).toEqual([rows[0]])
    expect(searchMdmRows(rows, ' xuqin1 ')).toEqual([rows[0]])
    expect(searchMdmRows(rows, '%')).toEqual([rows[1]])
    expect(searchMdmRows(rows, '未匹配')).toEqual([])
    expect(rows).toHaveLength(2)
  })
})
