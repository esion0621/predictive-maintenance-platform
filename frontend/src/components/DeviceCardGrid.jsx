import React, { useState } from 'react'
import { formatNumber, getAnomalyColor } from '../utils/formatter'
import './DeviceCardGrid.css'

const DeviceCardGrid = ({ devices, devicesInfo }) => {
  const [currentPage, setCurrentPage] = useState(1)
  const [searchId, setSearchId] = useState('')
  const [flippedCards, setFlippedCards] = useState(new Set())
  const pageSize = 12

  const merged = devices.map(device => {
    const info = devicesInfo.find(i => i.deviceId === device.deviceId)
    return {
      ...device,
      deviceType: info?.deviceType || '--',
      location: info?.location || '--'
    }
  })

  // 只有在线设备参与健康等级/异常统计；离线设备单独显示
  const filtered = searchId.trim() === ''
    ? merged
    : merged.filter(device => device.deviceId.toLowerCase().includes(searchId.toLowerCase()))

  const totalPages = Math.ceil(filtered.length / pageSize)
  const startIndex = (currentPage - 1) * pageSize
  const endIndex = startIndex + pageSize
  const currentDevices = filtered.slice(startIndex, endIndex)

  const goToPage = (page) => {
    setCurrentPage(Math.max(1, Math.min(page, totalPages)))
  }

  const handleSearchChange = (e) => {
    setSearchId(e.target.value)
    setCurrentPage(1)
  }

  const toggleFlip = (deviceId) => {
    setFlippedCards(prev => {
      const next = new Set(prev)
      if (next.has(deviceId)) next.delete(deviceId)
      else next.add(deviceId)
      return next
    })
  }

  if (merged.length === 0) {
    return <div className="no-devices">暂无设备数据</div>
  }

  return (
    <div className="device-card-container">
      <div className="device-search-bar">
        <input
          type="text"
          placeholder="🔍 按设备ID筛选..."
          value={searchId}
          onChange={handleSearchChange}
          className="device-search-input"
        />
      </div>

      <div className="device-card-grid">
        {currentDevices.map(device => {
          const isFlipped = flippedCards.has(device.deviceId)
          const online = device.online !== false
          const healthLevel = !online ? '离线' : device.anomalyScore >= 0.8 ? '危险' : device.anomalyScore > 0.5 ? '注意' : '健康'
          const healthClass = !online ? 'offline' : healthLevel === '健康' ? 'healthy' : healthLevel === '注意' ? 'caution' : 'danger'
          // 离线设备的读数/分数为 null，统一显示 --
          const showValue = (value, unit) => online ? `${formatNumber(value)} ${unit}` : '--'
          const scorePercent = online ? `${formatNumber(device.anomalyScore * 100)}%` : '--'
          const scoreWidth = online ? `${device.anomalyScore * 100}%` : '0%'
          return (
            <div key={device.deviceId} className="device-card-wrapper">
              <div className={`device-card-inner ${isFlipped ? 'flipped' : ''}`} onClick={() => toggleFlip(device.deviceId)}>
                {/* 正面 */}
                <div className="device-card-front">
                  <div className="device-card-header">
                    <div className="device-id-area">
                      <span className="device-icon">🖥️</span>
                      <span className="device-id">{device.deviceId}</span>
                    </div>
                    <span className="device-type-badge">{device.deviceType}</span>
                  </div>

                  <div className="sensor-grid">
                    <div className="sensor-item">
                      <div className="sensor-icon">🌡️</div>
                      <div className="sensor-info">
                        <div className="sensor-label">温度</div>
                        <div className="sensor-value">{showValue(device.temperature, '°C')}</div>
                      </div>
                    </div>
                    <div className="sensor-item">
                      <div className="sensor-icon">📳</div>
                      <div className="sensor-info">
                        <div className="sensor-label">振动</div>
                        <div className="sensor-value">{showValue(device.vibration, 'mm/s')}</div>
                      </div>
                    </div>
                    <div className="sensor-item">
                      <div className="sensor-icon">⚡</div>
                      <div className="sensor-info">
                        <div className="sensor-label">电流</div>
                        <div className="sensor-value">{showValue(device.current, 'A')}</div>
                      </div>
                    </div>
                    <div className="sensor-item">
                      <div className="sensor-icon">📈</div>
                      <div className="sensor-info">
                        <div className="sensor-label">压力</div>
                        <div className="sensor-value">{showValue(device.pressure, 'kPa')}</div>
                      </div>
                    </div>
                  </div>

                  <div className="device-card-footer">
                    <div className="anomaly-container">
                      <div className="anomaly-label">异常概率</div>
                      <div className="anomaly-progress">
                        <div
                          className="anomaly-progress-bar"
                          style={{ width: scoreWidth, backgroundColor: getAnomalyColor(device.anomalyScore || 0) }}
                        />
                      </div>
                      <div className="anomaly-percent">{scorePercent}</div>
                    </div>
                    <div className="location-info">
                      <span className="location-icon">📍</span>
                      <span className="location-text">{device.location}</span>
                    </div>
                  </div>
                </div>

                {/* 背面 */}
                <div className="device-card-back">
                  <div className="back-device-id">{device.deviceId}</div>
                  <div className="back-score-value" style={{ color: online ? getAnomalyColor(device.anomalyScore) : '#8892b0' }}>
                    {scorePercent}
                  </div>
                  <div className="back-score-label">异常概率</div>
                  <div className={`back-health-badge ${healthClass}`}>{healthLevel}</div>
                  <div className="back-location">📍 {device.location}</div>
                </div>
              </div>
            </div>
          )
        })}
      </div>

      {totalPages > 1 && (
        <div className="pagination">
          <button onClick={() => goToPage(1)} disabled={currentPage === 1} className="page-btn">首页</button>
          <button onClick={() => goToPage(currentPage - 1)} disabled={currentPage === 1} className="page-btn">上一页</button>
          <span className="page-info">第 {currentPage} / {totalPages} 页</span>
          <button onClick={() => goToPage(currentPage + 1)} disabled={currentPage === totalPages} className="page-btn">下一页</button>
          <button onClick={() => goToPage(totalPages)} disabled={currentPage === totalPages} className="page-btn">末页</button>
        </div>
      )}
    </div>
  )
}

export default DeviceCardGrid
