import React, { useEffect, useState } from 'react'
import KpiCard from '../components/KpiCard'
import DeviceCardGrid from '../components/DeviceCardGrid'
import TemperatureDistributionChart from '../components/TemperatureDistributionChart'
import AlarmList from '../components/AlarmList'
import { getDevicesLatest, getDevicesInfo, getRecentAlarms } from '../api/client'
import './Dashboard.css'

const Dashboard = () => {
  const [devicesLatest, setDevicesLatest] = useState([])
  const [devicesInfo, setDevicesInfo] = useState([])
  const [alarms, setAlarms] = useState([])
  const [loading, setLoading] = useState(true)

  const fetchData = async () => {
    try {
      const [latestRes, infoRes, alarmsRes] = await Promise.all([
        getDevicesLatest(),
        getDevicesInfo(),
        getRecentAlarms(20)
      ])
      setDevicesLatest(latestRes.data || [])
      setDevicesInfo(infoRes.data || [])
      setAlarms(alarmsRes.data || [])
    } catch (error) {
      console.error('获取数据失败', error)
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    fetchData()
    const interval = setInterval(fetchData, 5000)
    return () => clearInterval(interval)
  }, [])

  const totalDevices = devicesInfo.length
  const onlineDevices = devicesLatest.filter(d => d.online !== false).length
  // 只统计在线设备；阈值与 Flink JobConfig.ALARM_THRESHOLD 一致
  const abnormalDevices = devicesLatest.filter(d => d.online !== false && d.anomalyScore >= 0.8).length
  // 后端 Redis 只保留最近 100 条告警，这里请求 20 条，所以它是"最近告警数"，不是"今日告警数"
  const recentAlarms = alarms.length

  const statusClass = abnormalDevices > 5 ? 'danger' : abnormalDevices > 0 ? 'warning' : 'normal'
  const statusText = abnormalDevices > 5 ? '严重告警' : abnormalDevices > 0 ? '有异常' : (onlineDevices > 0 ? '系统正常' : '无在线设备')

  return (
    <div className="dashboard">
      <div className="dashboard-status">
        <span className={`status-badge ${statusClass}`}>{statusText}</span>
      </div>
      <h1 className="page-title">实时监控</h1>
      <div className="kpi-row">
        <KpiCard title="总设备数" value={totalDevices} icon="📊" color="#00d4ff" />
        <KpiCard title={`在线设备（异常 ${abnormalDevices}）`} value={onlineDevices} icon="⚠️" color="#ff2d55" />
        <KpiCard title="最近告警数（最多20条）" value={recentAlarms} icon="🔔" color="#ff6b35" />
      </div>
      <div className="dashboard-grid">
        <div className="card device-grid-card">
          <h3>设备状态卡片</h3>
          <DeviceCardGrid devices={devicesLatest} devicesInfo={devicesInfo} />
        </div>
        <div className="card trend-chart-card">
          <h3>设备实时温度分布（在线设备）</h3>
          <TemperatureDistributionChart devicesLatest={devicesLatest} />
        </div>
        <div className="card alarm-list-card">
          <h3>最新告警</h3>
          <AlarmList alarms={alarms} />
        </div>
      </div>
    </div>
  )
}

export default Dashboard
